import unittest

from learning.train_episode_catboost import build_episodes


class EpisodeTrainingTest(unittest.TestCase):
    def test_repeated_buys_one_episode_and_timeout_is_only_known_after_deadline(self):
        day = 86_400_000
        def row(now, action, key='one', cap=40_000, source=200):
            return dict(valid=True, package_name='family.fomo.app',
                        trader='Alice', coin='TKN', notification_key=key,
                        captured_time=now, post_time=now, market_cap=cap,
                        source_amount=source, action=action)
        rows = [row(1, 'bought'), row(2, 'bought', 'two', source=201),
                row(3, 'sold', 'sell', 45_000),
                row(4, 'bought', 'three', source=205), row(day + 180_005, 'bought', 'four')]
        data = build_episodes(rows)
        self.assertEqual(3, len(data))
        self.assertEqual(1, data.episode.iloc[:2].nunique())
        self.assertEqual([0.5, 0.5], list(data.weight.iloc[:2]))
        self.assertEqual(1, data.weight.iloc[2])
        self.assertGreater(data.known.iloc[2], day)
        self.assertLess(data.entry.iloc[2], day)


if __name__ == '__main__':
    unittest.main()
