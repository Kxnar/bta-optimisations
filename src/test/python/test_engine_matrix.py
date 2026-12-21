import sys
import unittest
from pathlib import Path
from contextlib import redirect_stdout
from io import StringIO
from tempfile import TemporaryDirectory
from unittest.mock import patch

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import render_matrix as matrix


class VulkanPair(unittest.TestCase):
    def test_dense_digest(self):
        profile = dict(rd=4, drop_trial=True)
        deps = {'probe.jar':'fixture'}
        def check(numbers):
            log=''.join(f'DROPS {n} {ns*1000000} {digest*64}\n' for n,ns,digest in numbers)
            return matrix.engine_scene(profile,dict(main_MB=1),log,deps,'jar','',1024)
        samples=[(0,120,'b'),(1,50,'b'),(2,30,'b'),(3,40,'b')]
        key,rows=check(samples)
        self.assertEqual(rows[0]['drop_ms'],40)
        with self.assertRaises(ValueError):
            check(samples[:3])
        with self.assertRaises(ValueError):
            check([*samples[:3],(3,40,'c')])
        profile['seed']=2128
        self.assertNotEqual(key,check(samples)[0])

    def test_pair_rejects_mixed_workload_and_order(self):
        with TemporaryDirectory() as scratch:
            paths=[]
            for i in range(4):
                path=Path(scratch)/str(i)
                path.write_text(str(Path(scratch)/('mod-'+str(i)))+'\n')
                paths.append(str(path))
            def compare(builds, seeds, inputs=paths):
                samples=[(seed,[dict(jar=jar,backend='vulkan')]) for jar,seed in zip(builds,seeds)]
                with patch.object(matrix,'process',side_effect=samples), redirect_stdout(StringIO()):
                    matrix.main(['--vulkan-pair',*inputs])
            compare('ABBA','1111')
            for builds,seeds in [('ABAB','1111'),('AAAA','1111'),('ABBA','1221')]:
                with self.assertRaises(ValueError):
                    compare(builds,seeds)
            with self.assertRaises(ValueError):
                compare('ABBA','1111',paths[:2]+paths[:2][::-1])
