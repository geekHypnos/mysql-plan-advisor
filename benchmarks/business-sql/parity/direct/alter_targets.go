// Probe the AST keys counted by the fixed CLI's rewrite branch, not emitted JSON findings.
package main

import (
	"encoding/json"
	"github.com/XiaoMi/soar/advisor"
	"github.com/XiaoMi/soar/ast"
	"os"
	"strings"
)

func main() {
	for _, sql := range []string{"CREATE TABLE App.T(id INT)", "ALTER TABLE app.t ADD x INT", "CREATE INDEX ix ON app.t(id)", "DROP INDEX ix ON app.t", "RENAME TABLE app.t TO app.u", "ALTER TABLE app.t RENAME TO app.u", "ALTER TABLE app.t RENAME INDEX ix TO iy", "ALTER TABLE app.t RENAME AS app.u", "ALTER TABLE app.t RENAME app.u", "ALTER TABLE other.t ADD y INT", "ALTER TABLE t ADD x INT", "ALTER TABLE `dual` ADD x INT", "ALTER TABLE app.`dual` ADD y INT", "CREATE VIEW App.v AS SELECT id FROM docs", "CREATE OR REPLACE VIEW app.v AS SELECT id FROM docs", "CREATE UNIQUE INDEX ux ON docs(id)", "ALTER TABLE docs ADD tag INT", "CREATE TABLE IF NOT EXISTS app.docs(id INT)", " CREATE INDEX ix ON app.docs(id)", "CREATE TABLE clone LIKE docs", "ALTER TABLE clone ADD a INT"} {
		q, err := advisor.NewQuery4Audit(sql)
		if err != nil {
			panic(err)
		}
		key := ""
		s := strings.TrimSpace(strings.ToLower(sql))
		if strings.HasPrefix(s, "create") || strings.HasPrefix(s, "alter") || strings.HasPrefix(s, "rename") {
			key = ast.AlterAffectTable(q.Stmt)
		}
		if err := json.NewEncoder(os.Stdout).Encode(map[string]string{"sql": sql, "countedKey": key}); err != nil {
			panic(err)
		}
	}
}
