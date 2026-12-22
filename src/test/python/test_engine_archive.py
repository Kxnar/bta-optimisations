import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
import run


class EngineArchive(unittest.TestCase):
    def setUp(self):
        scratch=tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        base=Path(scratch.name).resolve()
        root=patch.object(run,'OUT',base)
        root.start()
        self.addCleanup(root.stop)
        self.folder=base/'mod-test'
        self.folder.mkdir(mode=0o700)
        self.archive=self.folder/'client.jsa'
        self.archive.write_bytes(b'disposable test data')
        self.archive.chmod(0o400)
        record=self.folder/'run.json'
        record.write_text(json.dumps(dict(cds_key='key',cds='train',cds_hash=run.digest(self.archive))))
        record.chmod(0o600)

    def test_matching_training(self):
        self.assertEqual(self.archive,run.shared_archive(self.folder,'key'))
        with self.assertRaises(ValueError):
            run.shared_archive(self.folder,'changed-runtime-or-client')

    def test_corruption_and_alias(self):
        real=self.archive.rename(self.folder/'real')
        self.archive.symlink_to(real)
        with self.assertRaises(ValueError):
            run.shared_archive(self.folder,'key')
        self.archive.unlink()
        self.archive.write_bytes(b'corrupt')
        with self.assertRaises(ValueError):
            run.shared_archive(self.folder,'key')

    def test_permissions(self):
        self.archive.chmod(0o666)
        with self.assertRaises(ValueError):
            run.shared_archive(self.folder,'key')
