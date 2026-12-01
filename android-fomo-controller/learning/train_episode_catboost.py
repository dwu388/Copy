"""Train episode-weighted CatBoost using main's causal 24h paper labels."""
from __future__ import annotations

import argparse
import gzip
import hashlib
import json
from pathlib import Path
import tempfile

from catboost import CatBoostClassifier, CatBoostRegressor
import numpy as np
import pandas as pd
from sklearn.metrics import roc_auc_score, brier_score_loss

from learning.policy_labels import build_policy_labels, reference_net_roi


def episode_weights(frame: pd.DataFrame) -> np.ndarray:
    """Give each shared sell/timeout episode total weight one."""
    sizes = frame.groupby('episode', dropna=False).episode.transform('size').to_numpy()
    assert np.all(sizes > 0)
    return 1 / sizes


def training_frame(path: Path) -> pd.DataFrame:
    labels, _ = build_policy_labels(path)
    mature = labels.loc[labels.status.eq('RESOLVED')].copy()
    return pd.DataFrame(dict(trader=mature.trader.str.casefold(),
        market_cap=mature.entry_market_cap.astype(float),
        source_amount=mature.source_buy_usd.astype(float),
        entry=mature.entry_time.astype('int64'),
        known=mature.label_available_time.astype('int64'),
        episode=mature.lifecycle_group_id.astype(str),
        net=(reference_net_roi(mature) > 0).astype(int),
        roi=mature.realized_source_roi.astype(float).clip(-1, 3)))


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
    frame = training_frame(args.raw)
    observation_end = int(pd.read_csv(args.raw, usecols=['captured_time']).captured_time.max())
    train = frame[(frame.entry < train_end) & (frame.known < train_end)]
    val = frame[(frame.entry >= train_end) & (frame.entry < test_start) & (frame.known < test_start)]
    test = frame[(frame.entry >= test_start) & (frame.entry + 86_400_000 < observation_end)]
    if min(map(len, [train, val, test])) < 30:
        p.error('chronological train/validation/test each need at least 30 mature lots')
    traders = sorted(train.trader.unique())
    xt, xv, xe = (features(part, traders) for part in (train, val, test))
    common = dict(iterations=300, depth=5, learning_rate=0.04, l2_leaf_reg=8,
                  random_seed=2026, thread_count=2, verbose=False, allow_writing_files=False)
    classifier = CatBoostClassifier(loss_function='Logloss', **common)
    classifier.fit(xt, train.net, sample_weight=episode_weights(train))
    regressor = CatBoostRegressor(loss_function='RMSE', **common)
    regressor.fit(xt, train.roi, sample_weight=episode_weights(train))
    pv, pe = classifier.predict_proba(xv)[:, 1], classifier.predict_proba(xe)[:, 1]
    rv, re = regressor.predict(xv), regressor.predict(xe)
    reference = sorted(map(float, pv))
    # Validation supplies the rank distribution and the conservative ROI error.
    uncertainty = float(np.median(np.abs(rv - val.roi)))
    # Cross-language parity uses artificial feature combinations, never raw rows.
    examples = pd.DataFrame(dict(trader=[traders[0], traders[len(traders)//2], 'unseen-trader'],
        market_cap=[25_000.0, 75_000.0, 220_000.0],
        source_amount=[200.0, 1_000.0, 5_000.0]))
    xp = features(examples, traders)
    pp = classifier.predict_proba(xp)[:, 1]
    rr = regressor.predict(xp)
    fixtures = [dict(trader=row.trader, marketCap=float(row.market_cap),
        sourceBuyUsd=float(row.source_amount), probability=float(prob),
        predictedRoi=float(roi),
        confidenceRank=float(np.searchsorted(reference, prob, side='right') / len(reference)))
        for row, prob, roi in zip(examples.itertuples(index=False), pp, rr)]
    payload = dict(schemaVersion='copy_catboost_float_v1', modelId='episode_catboost_24h_v1',
                   trainedThrough=pd.to_datetime(train.known.max(), unit='ms', utc=True).isoformat(),
                   matchingRule='notification_24h_net_reference_v1',
                   labelContract='notification_24h_net_reference_v1', paperOnly=True,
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
