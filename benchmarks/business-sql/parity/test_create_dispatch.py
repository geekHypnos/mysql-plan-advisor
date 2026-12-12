import unittest
from check_create_dispatch import shape

class CreateFixtureGrammarTest(unittest.TestCase):
    sql="create table T (Id bigint(20) not null auto_increment) ENGINE=InnoDB AUTO_INCREMENT=3"
    def test_only_keyword_case_and_trivia_normalize(self):
        self.assertEqual(shape(self.sql),shape(self.sql.replace("create table","CREATE TABLE").replace("bigint(20)","BIGINT ( 20 )")+";"))
        for source,change in [(" T "," t "),("Id","id"),("20","10"),("=3","=1"),("InnoDB","Memory")]:
            self.assertNotEqual(shape(self.sql),shape(self.sql.replace(source,change)))
    def test_new_features_are_not_ignored(self):
        for q in [self.sql+" ROW_FORMAT=DYNAMIC", self.sql.replace("not null","null"),
                  self.sql.replace("bigint(20)","bigint(20) unsigned"), self.sql+"; SELECT 1"]:
            with self.assertRaises(ValueError):shape(q)
