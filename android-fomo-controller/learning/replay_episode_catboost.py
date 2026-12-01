"""Compare bundled forecast and episode CatBoost with the existing wallet ladder."""
import argparse
import gzip
import json
from pathlib import Path

import numpy as np
import pandas as pd
from learning.backtest_trader_guard import read_raw, simulate
from learning.core import read_payload, score_payload
from learning.train_episode_catboost import features


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('raw', type=Path)
    p.add_argument('catboost_artifact', type=Path)
    p.add_argument('--start', required=True)
    p.add_argument('--max-market-cap', type=float)
    p.add_argument('--min-source', type=float, default=1000)
    p.add_argument('--loss-limit', type=float, default=.20)
    p.add_argument('--strict-margin', action='store_true')
    args = p.parse_args()
    from learning.backtest_trader_guard import score_buys
    rows = read_raw(args.raw)
    start = int(pd.Timestamp(args.start, tz='UTC').timestamp() * 1000)
    legacy = read_payload(Path('app/src/main/assets/adaptive_hybrid_v2.json.gz'))
    cat = json.loads(gzip.decompress(args.catboost_artifact.read_bytes()))
    buys = [r for r in rows if r['valid'] and r['action'] == 'bought'
            and start <= r['captured_time'] < rows[-1]['captured_time'] - 86_400_000]
    x = features(pd.DataFrame(dict(trader=r['trader'].casefold(),
                                   market_cap=r['market_cap'], source_amount=r['source_amount'])
                              for r in buys), cat['traders'])
    def predict(ensemble):
        value = np.zeros(len(x), dtype=float)
        for tree in ensemble['trees']:
            leaf = np.zeros(len(x), dtype=int)
            for depth, (feature, border) in enumerate(tree['splits']):
                leaf |= (x[:, feature] > border).astype(int) << depth
            value += np.asarray(tree['leaves'])[leaf]
        return value * ensemble['scale'] + ensemble['bias']
    logits = predict(cat['classifier'])
    probabilities = np.where(logits >= 0, 1 / (1 + np.exp(-logits)), np.exp(logits) / (1 + np.exp(logits)))
    rois = predict(cat['regressor'])
    ref = np.asarray(cat['confidenceReference'])
    scores = {r['event_id']: dict(probability=float(prob), predicted_roi=float(roi),
                                 confidence=float(np.searchsorted(ref, prob, side='right') / len(ref)))
              for r, prob, roi in zip(buys, probabilities, rois)}
    baseline = score_buys(rows, legacy, start)
    report = {}
    for name, prediction, uncertainty in [('legacy', baseline, legacy['roiUncertaintyScale']),
                                           ('episode_catboost', scores, cat['roiUncertaintyScale'])]:
        # Only the forecast changes. Policy, 1:20 ladder, WARN semantics and fees stay fixed.
        payload = dict(config=legacy['config'], roiUncertaintyScale=uncertainty)
        result, ledger, _ = simulate(rows, payload, prediction, start, 'WARN', .5, max_cap=args.max_market_cap,
            min_source=args.min_source, strict_margin=args.strict_margin, loss_limit=args.loss_limit)
        off, off_ledger, _ = simulate(rows, payload, prediction, start, 'OFF', .5, max_cap=args.max_market_cap,
            min_source=args.min_source, strict_margin=args.strict_margin, loss_limit=args.loss_limit)
        assert ledger == off_ledger and result['final_cash'] == off['final_cash']
        report[name] = result
    print(json.dumps(report, indent=2, default=str))

if __name__ == '__main__':
    main()
