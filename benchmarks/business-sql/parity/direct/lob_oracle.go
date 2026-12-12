// Exercise the exact post-DDL counter called by IndexAdvisor, not the final online dispatch.
package main

import (
	"encoding/json"
	"fmt"
	"github.com/XiaoMi/soar/advisor"
	"github.com/XiaoMi/soar/common"
	"os"
)

func main() {
	common.Config.MaxTextColsCount = 2
	for _, c := range []struct{ ddl, expected string }{
		{"CREATE TABLE t(old_name INT,a LONGTEXT,b TINYBLOB)", "OK"},
		{"CREATE TABLE t(id INT, new_lob LONGTEXT, old_a TEXT, old_b BLOB)", "COL.007"},
		{"CREATE TABLE t(new_lob TEXT, id INT, old_a TEXT, old_b BLOB)", "COL.007"},
		{"CREATE TABLE t(id INT, old_a TEXT, new_lob VARCHAR(40), old_b BLOB)", "OK"},
		{"CREATE TABLE t(new_name MEDIUMTEXT,a LONGTEXT,b TINYBLOB)", "COL.007"},
		{"CREATE TABLE t(old_name INT,renamed VARCHAR(20),b TINYBLOB)", "OK"},
		{"CREATE TABLE t(id INT, history TEXT, title TEXT, payload BLOB, price DECIMAL(12,2), label VARCHAR(40))", "COL.007"},
		{"CREATE TABLE t(id INT, history TEXT, price DECIMAL(12,2), payload BLOB)", "OK"},
	} {
		q, err := advisor.NewQuery4Audit(c.ddl)
		if err != nil {
			panic(err)
		}
		r := q.RuleMaxTextColsCount()
		if r.Item != c.expected {
			panic(fmt.Sprintf("%s: %s", c.ddl, r.Item))
		}
		if err := json.NewEncoder(os.Stdout).Encode(map[string]string{"resultingDefinition": c.ddl, "code": r.Item, "severity": r.Severity}); err != nil {
			panic(err)
		}
	}
}
