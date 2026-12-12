// Run in the pinned source tree: pre-catalog observations, never database-backed recommendations.
package main

import (
	"encoding/json"
	"github.com/XiaoMi/soar/advisor"
	"github.com/XiaoMi/soar/ast"
	"github.com/XiaoMi/soar/common"
	"os"
	"sort"
)

func names(cs []*common.Column) []string {
	out := []string{}
	for _, c := range cs {
		n := c.Name
		if c.Table != "" {
			n = c.Table + "." + n
		}
		out = append(out, n)
	}
	sort.Strings(out)
	return out
}
func main() {
	var cases []struct{ Case, SQL string }
	if err := json.NewDecoder(os.Stdin).Decode(&cases); err != nil {
		panic(err)
	}
	type observation struct{ Eq, Range, Join []string }
	results := map[string]observation{}
	for _, c := range cases {
		q, err := advisor.NewQuery4Audit(c.SQL)
		if err != nil {
			panic(err)
		}
		joins := []*common.Column{}
		for _, set := range ast.FindJoinCols(q.Stmt) {
			joins = append(joins, set...)
		}
		results[c.Case] = observation{names(ast.FindWhereEQ(q.Stmt)), names(ast.FindWhereINEQ(q.Stmt)), names(joins)}
	}
	if err := json.NewEncoder(os.Stdout).Encode(results); err != nil {
		panic(err)
	}
}
