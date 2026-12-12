import unittest
from audit_locations import classify

class LocationTest(unittest.TestCase):
    def test_anchor_containment_and_exclusive_end(self):
        self.assertEqual("SAME_START",classify("SELECT x",7,[(7,8)]))
        self.assertEqual("INSIDE_LOCAL_SPAN",classify("SELECT x",7,[(6,8)]))
        self.assertEqual("OUTSIDE_LOCAL_SPANS",classify("SELECT x",7,[(0,7)]))
        self.assertEqual("NO_EXAMPLE_SPAN",classify("SELECT x",7,[]))
    def test_non_comparable_and_invalid_spans(self):
        for sql in ("SELECT '文'"," SELECT x","SELECT /*x*/ 1"):
            self.assertEqual("COORDINATE_MAPPING_REQUIRED",classify(sql,1,[]))
        with self.assertRaises(ValueError):classify("SELECT 1",0,[])
        with self.assertRaises(ValueError):classify("SELECT 1",1,[(7,9)])
