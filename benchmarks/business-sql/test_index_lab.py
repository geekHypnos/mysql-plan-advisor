import importlib.util
from pathlib import Path
import unittest
from unittest.mock import patch

base=Path(__file__).parent/'auto-optimize'
spec=importlib.util.spec_from_file_location('lab',base/'index_lab.py')
lab=importlib.util.module_from_spec(spec)
spec.loader.exec_module(lab)

class IndexLab(unittest.TestCase):
    def test_no_external_input(self):
        for arg in ['jdbc:mysql://host/db','--password','--sql','--mount','--ddl','--index','--image']:
            with self.assertRaises(ValueError):
                lab.main([arg])

    def test_fail_closed(self):
        with patch.dict('os.environ',{},clear=True), patch.object(lab.subprocess,'run') as run:
            with self.assertRaises(ValueError):
                lab.verify_engine()
            run.assert_not_called()

    def test_foreign_socket_and_missing_image(self):
        import sys
        sys.path.insert(0,str(base.parent/'public-cases/percona/live-year'))
        import dual_workload as engine
        with patch.dict('os.environ',{'COLIMA_HOME':'/tmp','DOCKER_HOST':'unix:///var/run/docker.sock'},clear=True):
            with self.assertRaises(ValueError):
                lab.verify_engine()
            with patch.object(engine,'external_engine'),patch.object(engine,'run',side_effect=RuntimeError) as run:
                with self.assertRaises(RuntimeError):
                    lab.verify_engine()
                run.assert_called_once_with('docker','image','inspect','--format','{{.Id}}','mysql:8.0.20')

    def test_forbid_jdbc_host_override_before_engine_checks(self):
        with patch.dict('os.environ',dict(COLIMA_HOME='/tmp', DOCKER_HOST='unix:///tmp/mysqlqa/docker.sock',
                                         TESTCONTAINERS_HOST_OVERRIDE='remote.invalid'),clear=True):
            with self.assertRaisesRegex(ValueError,'host override'):
                lab.verify_engine()
