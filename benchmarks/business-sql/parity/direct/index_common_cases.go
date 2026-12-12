// Offline oracle for common.TestSQLs. Keep nested cases explicitly unobserved:
// the fixed recursive path calls NewAdvisor again with TestDSN already disabled.
package main

import (
	"encoding/json"
	"github.com/XiaoMi/soar/advisor"
	"github.com/XiaoMi/soar/ast"
	"github.com/XiaoMi/soar/common"
	"github.com/XiaoMi/soar/database"
	"github.com/XiaoMi/soar/env"
	"os"
	"sort"
)

func main() {
	common.Log.SetLevel(0)
	common.Config.OnlineDSN.Disable = true
	common.Config.IdxPrefix = "idx_"
	queries := common.TestSQLs
	if len(os.Args) == 2 && os.Args[1] == "--join-controls" {
		queries = []string{
			"SELECT * FROM a l LEFT JOIN b r USING(id)",
			"SELECT * FROM db.a l LEFT JOIN db.b r USING(id)",
			"SELECT * FROM db.a l LEFT JOIN db.b r ON l.id=r.id",
			"SELECT * FROM db.a l,db.b r WHERE l.id=r.id",
			"SELECT * FROM a l JOIN b r ON l.x=r.x JOIN c s USING(id)",
			"SELECT * FROM a l JOIN b r USING(id) JOIN c s USING(id)",
			"SELECT * FROM a l JOIN b r ON l.id=r.id WHERE l.x=r.x",
			"SELECT * FROM a l LEFT JOIN b r ON l.id=r.id WHERE l.id=1",
		}
	}
	for n, sql := range queries {
		out := map[string]interface{}{"ordinal": n, "sql": sql}
		q, err := advisor.NewQuery4Audit(sql)
		switch {
		case err != nil || q.Stmt == nil:
			out["status"] = "NO_PARSED_STATEMENT"
		case len(ast.FindSubquery(0, q.Stmt)) != 0:
			out["status"] = "RECURSIVE_ADVISOR_REQUIRES_ENV"
		default:
			c := database.Connector{}
			common.Config.TestDSN.Disable = false
			a, err := advisor.NewAdvisor(env.NewVirtualEnv(&c), c, *q)
			common.Config.TestDSN.Disable = true
			if err != nil || a == nil {
				out["status"] = "NO_ADVISOR"
				break
			}
			ddl := []string{}
			for _, v := range a.IndexAdvise() {
				ddl = append(ddl, v.DDL)
			}
			sort.Strings(ddl)
			out["ddl"] = ddl
			out["status"] = "OBSERVED"
		}
		if err := json.NewEncoder(os.Stdout).Encode(out); err != nil {
			panic(err)
		}
	}
}
