// Probe the pinned AST callback, not the CLI: supply only an in-memory column catalog.
package main

import (
	"bufio"
	"encoding/json"
	"os"

	"github.com/XiaoMi/soar/ast"
	"github.com/XiaoMi/soar/common"
)

func main() {
	common.Config.TestDSN.Disable = false
	catalog := common.TableColumns{"fixture": {"t1": {{DB: "fixture", Table: "t1", Name: "id"}}, "t2": {{DB: "fixture", Table: "t2", Name: "id"}}}}
	inputs := []string{
		"SELECT * FROM t1 WHERE id IN (SELECT id FROM t2);",
		"SELECT * FROM t1 WHERE id NOT IN (SELECT id FROM t2);",
		"SELECT * FROM t1 WHERE NOT EXISTS (SELECT id FROM t2 WHERE t1.id=t2.id);",
	}
	if len(os.Args) == 2 && os.Args[1] == "-stdin" {
		inputs = nil
		scan := bufio.NewScanner(os.Stdin)
		for scan.Scan() {
			inputs = append(inputs, scan.Text())
		}
		if err := scan.Err(); err != nil {
			panic(err)
		}
	}
	for _, sql := range inputs {
		rw := ast.NewRewrite(sql)
		rw.Columns = catalog
		fixed := rw.RewriteSubQuery2Join().NewSQL
		if err := json.NewEncoder(os.Stdout).Encode(map[string]string{"input": sql, "fixed": fixed}); err != nil {
			panic(err)
		}
	}
}
