"""Fit an episode-weighted CatBoost forecast on causally mature raw notifications.

A source sell settles all earlier buys for that trader/ticker in one episode;
remaining lots expire after 24h using only fresh observed quotes. This is a
reference-price proxy, not proof of execution or token identity.
"""
from __future__ import annotations

import argparse
from collections import defaultdict
import gzip
import hashlib
import json
import math
from pathlib import Path
import tempfile

from catboost import CatBoostClassifier, CatBoostRegressor
import numpy as np
import pandas as pd
from sklearn.metrics import roc_auc_score, brier_score_loss

from learning.backtest_trader_guard import read_raw, Quotes
from learning.trader_guard import HOLD_MS, net_reference


def build_episodes(rows):
    quotes = Quotes()
    open_lots = defaultdict(list)
    seen = {}
    settled = []
    sweep = rows[0]['captured_time'] + 180_000

    def settle(lots, time, cap, episode):
        for lot in lots:
            net = net_reference(lot['source_amount'], lot['market_cap'], cap)
            settled.append(dict(trader=lot['trader'].casefold(), market_cap=lot['market_cap'],
                                source_amount=lot['source_amount'], entry=lot['captured_time'],
                                known=time, episode=episode, net=int(net > 0),
                                roi=min(3.0, max(-1.0, cap / lot['market_cap'] - 1 if cap else -1.0)),
                                weight=1 / len(lots)))

    def expire(now):
        for key, lots in list(open_lots.items()):
            overdue = [lot for lot in lots if lot['captured_time'] + HOLD_MS < now]
            if overdue:
                cap = quotes.get(*key, now)
                settle(overdue, now, cap, f'{key}|timeout@{now}')
                open_lots[key] = [lot for lot in lots if lot not in overdue]

    for row in rows:
        now = row['captured_time']
        while sweep < now:
            expire(sweep)
            sweep += 180_000
        quotes.add(row)
        expire(now)
        if not row['valid']:
            continue
        key = row['trader'].casefold(), row['coin'].casefold()
        fp = (row['action'], *key, row['market_cap'], row['source_amount'])
        previous = seen.get(fp)
        if previous is not None and row['post_time'] - previous < 180_000:
            continue
        seen[fp] = row['post_time']
        if row['action'] == 'bought':
            open_lots[key].append(row)
        else:
            lots = [r for r in open_lots[key] if r['captured_time'] < now]
            open_lots[key] = [r for r in open_lots[key] if r['captured_time'] >= now]
            if lots:
                settle(lots, now, row['market_cap'], f'{key}|sell@{now}')
    # Never synthesize labels for lots whose full horizon has not passed.
    return pd.DataFrame(settled)


def features(frame, traders):
    x = np.zeros((len(frame), 2 + len(traders)), dtype=np.float32)
    x[:, 0] = np.log1p(frame.market_cap.to_numpy(dtype=float))
    x[:, 1] = np.log1p(frame.source_amount.to_numpy(dtype=float))
    index = {name: i for i, name in enumerate(traders)}
    for row, name in enumerate(frame.trader):
        if name in index:
            x[row, index[name] + 2] = 1.0
    return x


def compact(model):
    with tempfile.TemporaryDirectory() as temp:
        path = Path(temp) / 'model.json'
        model.save_model(str(path), format='json')
        original = json.loads(path.read_text())
    assert all(split['split_type'] == 'FloatFeature'
               for tree in original['oblivious_trees'] for split in tree['splits'])
    assert all(feature['flat_feature_index'] == feature['feature_index']
               for feature in original['features_info']['float_features'])
    return dict(scale=original['scale_and_bias'][0], bias=original['scale_and_bias'][1][0],
                trees=[dict(splits=[[s['float_feature_index'], s['border']] for s in tree['splits']],
                            leaves=tree['leaf_values']) for tree in original['oblivious_trees']])


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('raw', type=Path)
    p.add_argument('output', type=Path)
    p.add_argument('--train-before', required=True)
    p.add_argument('--test-start', required=True)
    args = p.parse_args()
    train_end = int(pd.Timestamp(args.train_before, tz='UTC').timestamp() * 1000)
    test_start = int(pd.Timestamp(args.test_start, tz='UTC').timestamp() * 1000)
    if train_end >= test_start:
        p.error('train-before must precede test-start')
    rows = read_raw(args.raw)
    frame = build_episodes(rows)
    train = frame[(frame.entry < train_end) & (frame.known < train_end)]
    val = frame[(frame.entry >= train_end) & (frame.entry < test_start) & (frame.known < test_start)]
    test = frame[(frame.entry >= test_start) & (frame.entry + HOLD_MS < rows[-1]['captured_time'])]
    if min(map(len, [train, val, test])) < 30:
        p.error('chronological train/validation/test each need at least 30 mature lots')
    traders = sorted(train.trader.unique())
    xt, xv, xe = (features(part, traders) for part in (train, val, test))
    common = dict(iterations=300, depth=5, learning_rate=0.04, l2_leaf_reg=8,
                  random_seed=2026, thread_count=2, verbose=False, allow_writing_files=False)
    classifier = CatBoostClassifier(loss_function='Logloss', **common)
    classifier.fit(xt, train.net, sample_weight=train.weight.to_numpy())
    regressor = CatBoostRegressor(loss_function='RMSE', **common)
    regressor.fit(xt, train.roi, sample_weight=train.weight.to_numpy())
    pv, pe = classifier.predict_proba(xv)[:, 1], classifier.predict_proba(xe)[:, 1]
    rv, re = regressor.predict(xv), regressor.predict(xe)
    reference = sorted(map(float, pv))
    # Validation supplies the rank distribution and the conservative ROI error.
    uncertainty = float(np.median(np.abs(rv - val.roi)))
    fixtures = []
    for part, x in [(train.head(3), xt[:3]), (val.head(3), xv[:3]), (test.head(3), xe[:3])]:
        pp = classifier.predict_proba(x)[:, 1]
        rr = regressor.predict(x)
        for (_, item), prob, roi in zip(part.iterrows(), pp, rr):
            fixtures.append(dict(trader=item.trader, marketCap=float(item.market_cap),
                                 sourceBuyUsd=float(item.source_amount), probability=float(prob),
                                 predictedRoi=float(roi),
                                 confidenceRank=float(np.searchsorted(reference, prob, side='right') / len(reference))))
    payload = dict(schemaVersion='copy_catboost_float_v1', modelId='episode_catboost_local_v1',
                   trainedThrough=pd.to_datetime(train.known.max(), unit='ms', utc=True).isoformat(),
                   matchingRule='first_source_sell_or_24h_timeout_episode',
                   roiUncertaintyScale=uncertainty, traders=traders,
                   confidenceReference=reference, classifier=compact(classifier),
                   regressor=compact(regressor), fixtures=fixtures)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with args.output.open("wb") as f:
        f.write(gzip.compress(json.dumps(payload, separators=(',', ':')).encode(), mtime=0))
    print(json.dumps(dict(input_sha256=hashlib.sha256(args.raw.read_bytes()).hexdigest(),
                          train_lots=len(train), train_episodes=train.episode.nunique(),
                          validation_lots=len(val), validation_episodes=val.episode.nunique(),
                          test_lots=len(test), test_episodes=test.episode.nunique(),
                          validation_auc=float(roc_auc_score(val.net, pv)),
                          test_auc=float(roc_auc_score(test.net, pe)),
                          validation_brier=float(brier_score_loss(val.net, pv)),
                          test_brier=float(brier_score_loss(test.net, pe)),
                          test_wins_top_decile=int(test.net.iloc[np.argsort(-pe)[:max(1, len(test)//10)]].sum()),
                          test_count_top_decile=max(1, len(test)//10),
                          roi_median_absolute_error=uncertainty,
                          artifact_sha256=hashlib.sha256(args.output.read_bytes()).hexdigest()), indent=2))


if __name__ == '__main__':
    main()
