"""The temporary ASCII runtime path must point to both original external disk files."""
import importlib.util
from pathlib import Path
import tempfile
import unittest

spec=importlib.util.spec_from_file_location("dual_workload",Path(__file__).parent/"public-cases/percona/live-year/dual_workload.py")
dual=importlib.util.module_from_spec(spec)
spec.loader.exec_module(dual)

class ExternalDisksTest(unittest.TestCase):
    def test_reject_substitution_even_on_same_filesystem(self):
        with tempfile.TemporaryDirectory() as d:
            volume=Path(d)/"volume"; storage=volume/"colima"; home=Path(d)/"runtime"
            for name in ("_lima/colima-mysqlqa/disk","_lima/_disks/colima-mysqlqa/datadisk"):
                disk=storage/name;disk.parent.mkdir(parents=True);disk.touch()
                alias=home/name;alias.parent.mkdir(parents=True);alias.symlink_to(disk)
            dual.verify_disks(home,storage,volume.resolve())
            alias.unlink();alias.touch()
            with self.assertRaisesRegex(ValueError,"not using"):
                dual.verify_disks(home,storage,volume.resolve())
            disk.unlink();disk.symlink_to(alias)
            with self.assertRaisesRegex(ValueError,"outside expected volume"):
                dual.verify_disks(home,storage,volume.resolve())

    def test_mysql_greeting_before_workload(self):
        from unittest.mock import patch, MagicMock
        sock=MagicMock()
        stream=sock.__enter__.return_value.makefile.return_value.__enter__.return_value
        stream.read.return_value=b"\x4a\x00\x00\x00\x0a8.0.44\x00"
        with patch.object(dual.socket,"create_connection",side_effect=[OSError(),sock,sock]), patch.object(dual.time,"sleep"):
            dual.wait_for_forward("3306","8.0.44")
            with self.assertRaisesRegex(ValueError,"unexpected MySQL"):
                dual.wait_for_forward("3306","8.0.20")
        sock.__enter__.return_value.sendall.assert_not_called()
