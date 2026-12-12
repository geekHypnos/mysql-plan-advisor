// Probe the fixed CLA.016 column collection stage only. No DB or UPDATE execution.
package main

import (
	"encoding/json"
	"fmt"
	"github.com/XiaoMi/soar/ast"
	"os"
	"reflect"
	"vitess.io/vitess/go/vt/sqlparser"
)

func main() {
	for _, c := range []struct {
		sql   string
		names []string
	}{
		{"UPDATE t SET id=2 WHERE v=1", []string{"id"}},
		{"UPDATE t SET v=id WHERE v=1", []string{"v", "id"}},
		{"UPDATE t SET v=1 WHERE id=1", []string{"v"}},
		{"UPDATE `t` a JOIN t b ON a.id=b.id SET `b`.`id`=2", []string{"id"}},
	} {
		stmt, err := sqlparser.Parse(c.sql)
		if err != nil {
			panic(err)
		}
		names := []string{}
		err = sqlparser.Walk(func(n sqlparser.SQLNode) (bool, error) {
			if _, ok := n.(*sqlparser.UpdateExpr); ok {
				for _, col := range ast.FindAllCols(n) {
					names = append(names, col.Name)
				}
			}
			return true, nil
		}, stmt)
		if err != nil || !reflect.DeepEqual(names, c.names) {
			panic(fmt.Sprintf("%s: %v (%v)", c.sql, names, err))
		}
		if err := json.NewEncoder(os.Stdout).Encode(map[string]interface{}{"sql": c.sql, "columnsBeforeMetadata": names}); err != nil {
			panic(err)
		}
	}
}
