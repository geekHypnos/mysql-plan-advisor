// Direct IndexAdvisor callback, before optional database completion. No DSN is opened.
package main

import (
	"encoding/json"
	"github.com/XiaoMi/soar/advisor"
	"github.com/XiaoMi/soar/common"
	"github.com/XiaoMi/soar/database"
	"github.com/XiaoMi/soar/env"
	"os"
)

func main() {
	for _, sql := range []string{
		"SELECT a FROM t WHERE a=1 GROUP BY a",
		"SELECT a FROM t WHERE b=1 GROUP BY a",
		"SELECT a FROM t WHERE a IN (1,2) GROUP BY a",
		"SELECT x.a FROM t x JOIN t y ON x.b=y.b WHERE y.a=1 GROUP BY x.a",
		"SELECT x.a FROM t x JOIN t y ON x.b=y.b WHERE x.a=1 GROUP BY x.a",
		"SELECT a FROM t WHERE a=1 OR b=2 GROUP BY a",
	} {
		q, err := advisor.NewQuery4Audit(sql)
		if err != nil {
			panic(err)
		}
		c := database.Connector{Database: "fixture"}
		v := env.NewVirtualEnv(&c)
		common.Config.TestDSN.Disable = false
		a, err := advisor.NewAdvisor(v, c, *q)
		if err != nil {
			panic(err)
		}
		r := a.RuleGroupByConst()
		if err := json.NewEncoder(os.Stdout).Encode(map[string]string{"sql": sql, "code": r.Item}); err != nil {
			panic(err)
		}
	}
}
