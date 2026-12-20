import json
import os
import sys
import tempfile
import unittest
from unittest import mock

import install


class InstallTest(unittest.TestCase):
    def run_with(self, script: str, params: dict) -> dict:
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "installer.py")
            with open(path, "w") as f:
                f.write(script)
            with mock.patch.dict(os.environ, {install.COMMAND_ENV: f"{sys.executable} {path}"}):
                return install.install(params)

    def test_passes_the_request_and_returns_the_result(self):
        script = "import json,sys\nr=json.load(sys.stdin)\nprint('working')\nprint(json.dumps({'status':'proposed','message':'PR for '+r['name'],'url':'https://git.example/pull/1'}))\n"
        self.assertEqual(
            self.run_with(script, {"kind": "mcp", "action": "add", "name": "weather"}),
            {"status": "proposed", "message": "PR for weather", "url": "https://git.example/pull/1"})

    def test_drops_a_link_that_isnt_https_and_reports_a_crash(self):
        script = "print('{\"status\":\"applied\",\"url\":\"javascript:x\"}')"
        self.assertEqual(self.run_with(script, {"name": "x"}), {"status": "applied", "message": ""})
        crashed = self.run_with("import sys\nsys.exit('no token')", {"name": "x"})
        self.assertEqual(crashed, {"status": "failed", "message": "The installer failed: no token"})

    def test_refuses_without_a_command_or_with_a_plain_key(self):
        with mock.patch.dict(os.environ, {install.COMMAND_ENV: ""}):
            self.assertEqual(install.install({"name": "x"})["status"], "failed")
        with mock.patch.dict(os.environ, {install.COMMAND_ENV: "true"}):
            self.assertIn("Not an install request", install.install({"name": "x", "key": "sk"})["message"])


if __name__ == "__main__":
    unittest.main()
