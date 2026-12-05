// Reports fixed-version SOAR dispatch without connecting to a database.
// stdin CSV: probe_id,sample. pass a new output path to keep upstream logs separate.
package main

import (
	"encoding/csv"
	"fmt"
	"github.com/XiaoMi/soar/advisor"
	"github.com/XiaoMi/soar/common"
	"io"
	"os"
	"sort"
	"strings"
	"vitess.io/vitess/go/vt/sqlparser"
)

func names(m map[string]bool) string {
	a := make([]string, 0, len(m))
	for k := range m {
		a = append(a, k)
	}
	sort.Strings(a)
	return strings.Join(a, "|")
}
func main() {
	reader := csv.NewReader(os.Stdin)
	output, err := os.OpenFile(os.Args[1], os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0600)
	if err != nil {
		panic(err)
	}
	defer output.Close()
	writer := csv.NewWriter(output)
	if err := writer.Write([]string{"probe_id", "vitess_root", "vitess_walk_types", "tidb_roots", "registered_nonignored", "default_findings", "one_byte_policy"}); err != nil {
		panic(err)
	}
	for {
		r, err := reader.Read()
		if err == io.EOF {
			break
		}
		if err != nil {
			panic(err)
		}
		if len(r) != 2 {
			panic("expected id,sql")
		}
		q, _ := advisor.NewQuery4Audit(r[1])
		nodes := map[string]bool{}
		ti := map[string]bool{}
		hits := map[string]bool{}
		if q.Stmt != nil {
			if err := sqlparser.Walk(func(n sqlparser.SQLNode) (bool, error) { nodes[fmt.Sprintf("%T", n)] = true; return true, nil }, q.Stmt); err != nil {
				panic(err)
			}
		}
		for _, n := range q.TiStmt {
			ti[fmt.Sprintf("%T", n)] = true
		}
		tested := 0
		for id, rule := range advisor.HeuristicRules {
			if advisor.IsIgnoreRule(id) {
				continue
			}
			tested++
			if rule.Func(q).Item == id && id != "OK" {
				hits[id] = true
			}
		}
		old := common.Config.SpaghettiQueryLength
		common.Config.SpaghettiQueryLength = 1
		one := q.RuleSpaghettiQueryAlert().Item
		common.Config.SpaghettiQueryLength = old
		if err := writer.Write([]string{r[0], fmt.Sprintf("%T", q.Stmt), names(nodes), names(ti), fmt.Sprint(tested), names(hits), one}); err != nil {
			panic(err)
		}
	}
	writer.Flush()
	if err := writer.Error(); err != nil {
		panic(err)
	}
}
