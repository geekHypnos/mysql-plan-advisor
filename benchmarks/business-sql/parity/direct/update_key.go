// Invoke the full callback with a known in-memory SHOW INDEX catalog, not a server.
// Both columns have a single-column unique index, so no sampling query is needed.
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
	for _, sql := range []string{"UPDATE t SET id=2 WHERE v=1", "UPDATE t SET v=id WHERE v=1", "UPDATE t SET v=id+1", "UPDATE t SET v=ABS(id)", "UPDATE t SET v=1 WHERE id=1", "UPDATE t SET v=v+1", "UPDATE t x SET x.v=x.id WHERE x.v=1", "UPDATE t SET v='id'"} {
		q, err := advisor.NewQuery4Audit(sql)
		if err != nil {
			panic(err)
		}
		c := database.Connector{Database: "fixture"}
		e := env.NewVirtualEnv(&c)
		common.Config.OnlineDSN.Disable = true
		common.Config.TestDSN.Disable = false
		a, err := advisor.NewAdvisor(e, c, *q)
		common.Config.TestDSN.Disable = true
		if err != nil {
			panic(err)
		}
		a.IndexMeta = map[string]map[string]*database.TableIndexInfo{"fixture": {"t": {TableName: "t", Rows: []database.TableIndexRow{{KeyName: "PRIMARY", ColumnName: "id"}, {KeyName: "uk_v", ColumnName: "v"}}}}}
		r := a.RuleUpdatePrimaryKey()
		if err := json.NewEncoder(os.Stdout).Encode(map[string]string{"sql": sql, "code": r.Item}); err != nil {
			panic(err)
		}
	}
}
