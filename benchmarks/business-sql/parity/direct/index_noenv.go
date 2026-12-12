// Run against pinned SOAR in a separate process. No DSNs or database handles.
package main

import (
	"encoding/json"
	"github.com/XiaoMi/soar/advisor"
	"github.com/XiaoMi/soar/common"
	"github.com/XiaoMi/soar/database"
	"github.com/XiaoMi/soar/env"
	"os"
	"sort"
)

func main() {
	for _, prefix := range []string{"idx_", "qa_"} {
		common.Config.IdxPrefix = prefix
		for _, sql := range []string{"select * from t where a=1", "select * from biz.orders o where o.total >= 100", "update t set b=1 where a=1", "select * from t order by a", "select a from t group by a",
			"select * from t where t.a=1",
			"select * from t x where x.a=1",
			"select * from t x where x.a=1 and x.b=2",
			"select * from t x join t y on x.a=y.a where y.a=7",
			"select * from t x join t y on x.a=y.a where x.b=1 and y.b=2",
			"select * from t T where T.a=1",
			"select * from biz.t where a=1",
			"select * from biz.t x where x.a=1",
			"select * from t x where a=1",
			"select t.a from t group by t.a",
			"select * from biz.t where a=1 and b>=2 and c>3",
			"select * from biz.t where a=1 order by b",
			"select a from biz.t group by a order by b",
			"select * from biz.t where abs(a)=1 order by b",
			"select * from biz.t where a=1 or b=2",
			"select * from biz.t where a like 'foo%'",
			"select * from biz.t where a like '%foo'",
			"select * from biz.t where a in (1,2)",
			"update biz.t set b=3 where a=1",
			"delete from biz.t where a=1",
			"update biz.t set b=3",
			"insert into biz.dest(a) values (1)",
			"insert into biz.dest(a) select a from biz.src where b=1",
			"replace into biz.dest(a) select a from biz.src where b=1",
			"select * from biz.t where a <=> 1",
			"select * from biz.t where a <=> null",
			"update biz.t set b=2 where a <=> 1",
			"select * from biz.t where a is true",
			"select * from biz.t where a is false",
			"select * from biz.t where a is not true",
			"select * from biz.t where a is not false",
			"select * from biz.t where a is true and b is not false",
			"select * from biz.t where a > 1 and b is false",
			"select * from biz.t where a is not true and b > 1",
			"select * from biz.t where a is true and b > 1 and c > 2",
			"select * from biz.t where a not like 'foo%'",
			"select * from biz.t where a not like '%foo'",
			"select * from biz.t where a not like '_foo'",
			"select * from biz.t where a not between 1 and 4",
			"select * from biz.t where a not in (1,2)",
			"select * from biz.t where a like '_foo'",
			"select * from biz.t where a like '_'",
			"select * from biz.t where a like ''",
			"select * from biz.t where a not like ''",
			"select * from biz.t where a like '%'",
			"select * from biz.t order by a",
			"select * from biz.t where a>1 order by b",
			"select * from biz.t where a>1 group by b",
			"select * from biz.t where a=1 group by b order by c",
			"select * from biz.t where a=1 and abs(b)=2 order by c",
			"select * from biz.t where a=1 and b>2 order by c",
			"select * from biz.t where a>1 and b>2 order by c",
			"select * from biz.t where a=1 order by b,c",
			"select * from biz.t where a=1 order by b desc,c asc",
			"select * from biz.t where a=1 group by b,c",
			"select * from biz.t where a is null order by b",
			"select * from biz.t where a in (1,2) order by b",
			"select * from biz.t where a between 4 and 1",
			"select * from biz.t where a not between 4 and 1",
			"select * from biz.t where a between 4 and 1 and b>0",
			"select * from biz.t where a not between 4 and 1 and b>0",
			"select * from biz.t where a is not null and b>1",
			"select * from biz.t where a>1 and b is not null",
			"select * from biz.t where a in (1,null) and b>2",
			"select * from biz.t where a in (null) and b>2",
			"select * from biz.t where a in (null,null)",
			"select * from biz.t where a!=1 and b>1",
			"select * from biz.t where 1=a and b>1",
			"select * from biz.t where 1<a and b>1",
		} {
			q, err := advisor.NewQuery4Audit(sql)
			if err != nil {
				panic(err)
			}
			// NewAdvisor rejects a disabled test DSN even for AST-only construction.
			// These fixed cases have no subqueries; IndexAdvise runs with both DSNs disabled.
			c := database.Connector{}
			common.Config.OnlineDSN.Disable = true
			common.Config.TestDSN.Disable = false
			a, err := advisor.NewAdvisor(env.NewVirtualEnv(&c), c, *q)
			common.Config.TestDSN.Disable = true
			if err != nil {
				panic(err)
			}
			ddl := []string{}
			for _, i := range a.IndexAdvise() {
				ddl = append(ddl, i.DDL)
			}
			sort.Strings(ddl)
			if err := json.NewEncoder(os.Stdout).Encode(map[string]interface{}{"sql": sql, "prefix": prefix, "ddl": ddl}); err != nil {
				panic(err)
			}
		}
	}
}
