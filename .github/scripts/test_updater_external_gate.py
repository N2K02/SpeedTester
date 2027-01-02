import unittest
from emulator_check import explicit_github_outage

class ExternalGateTest(unittest.TestCase):
    def test_specific_runner_failure_only(self):
        for label in [
            "Failed to connect to api.github.com/127.0.0.2:443",
            "GitHub is limiting update checks from this network (HTTP 403). Try again in about an hour.",
            "GitHub is limiting update checks from this network (HTTP 429). Try again in about an hour.",
        ]:
            self.assertEqual(explicit_github_outage([label]),label)
        for label in ["HTTP 403","Unable to check for updates","Metadata parse failed",
                      "Failed to connect to api.github.com/192.0.2.1:443",
                      "Failed to connect to api.github.com/127.0.0.2:443 extra"]:
            self.assertIsNone(explicit_github_outage([label]))

if __name__=="__main__":
    unittest.main()
