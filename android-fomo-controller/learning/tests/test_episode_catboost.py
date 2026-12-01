import unittest
import pandas as pd
from learning.train_episode_catboost import episode_weights


class EpisodeTrainingTest(unittest.TestCase):
    def test_shared_episode_has_unit_total_weight(self):
        frame = pd.DataFrame({'episode': ['sell-A', 'sell-A', 'timeout-B', 'sell-C', 'sell-C', 'sell-C']})
        self.assertEqual([0.5, 0.5, 1.0, 1 / 3, 1 / 3, 1 / 3], list(episode_weights(frame)))


if __name__ == '__main__':
    unittest.main()
