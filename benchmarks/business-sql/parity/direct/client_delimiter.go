// Exercise the pinned direct callback on raw client text, before CLI splitting.
package main

import (
	"encoding/json"
	"os"

	"github.com/XiaoMi/soar/advisor"
	"github.com/XiaoMi/soar/common"
)

func main() {
	enc := json.NewEncoder(os.Stdout)
	for _, tc := range [][2]string{
		{"USE db", ";"}, {"USE db;", ";"}, {"SHOW DATABASES_EXTRA", ";"},
		{"SHOW DATABASES_EXTRA;", ";"}, {"SHOW DATABASES2", "//"},
		{"USE s//", "//"}, {"USE s;", "//"}, {"USE s;\n", ";"},
		{"USE\vdb", ";"}, {"SHOW\vDATABASES", ";"}, {"USE\fdb", ";"},
		{" SHOW DATABASES", ";"}, {"SELECT 'USE db'", ";"}, {"USE", ";"},
	} {
		common.Config.Delimiter = tc[1]
		q := advisor.Query4Audit{Query: tc[0]}
		r := q.RuleAddDelimiter()
		if err := enc.Encode(map[string]string{"sql": tc[0], "delimiter": tc[1], "code": r.Item}); err != nil {
			panic(err)
		}
	}
}
