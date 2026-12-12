// Freeze term identity and display flags, not translated prose or database results.
package main

import (
	"encoding/json"
	"github.com/XiaoMi/soar/common"
	"github.com/XiaoMi/soar/database"
	"os"
	"sort"
	"strings"
)

type term struct {
	Field, Name string
	Highlight   bool
}
type row struct{ Select, Access, Extra string }

func translate(rows []row) []term {
	e := database.ExplainInfo{}
	for _, r := range rows {
		e.ExplainRows = append(e.ExplainRows, database.ExplainRow{SelectType: r.Select, AccessType: r.Access, Extra: r.Extra})
	}
	terms := []term{}
	field := ""
	for _, line := range strings.Split(database.ExplainInfoTranslator(&e), "\n") {
		switch line {
		case "#### SelectType信息解读":
			field = "select_type"
		case "#### Type信息解读":
			field = "type"
		case "#### Extra信息解读":
			field = "extra"
		}
		if strings.HasPrefix(line, "* ") {
			parts := strings.SplitN(line, "**", 3)
			if len(parts) == 3 {
				terms = append(terms, term{field, parts[1], strings.Contains(parts[0], "☠")})
			}
		}
	}
	return terms
}
func main() {
	var rows []row
	keys := func(m map[string]string) []string {
		var k []string
		for s := range m {
			k = append(k, s)
		}
		sort.Strings(k)
		return k
	}
	for _, s := range keys(database.ExplainSelectType) {
		rows = append(rows, row{s, "unrecognized", ""})
	}
	for _, s := range keys(database.ExplainAccessType) {
		rows = append(rows, row{"UNKNOWN", s, ""})
	}
	for _, s := range keys(database.ExplainExtra) {
		rows = append(rows, row{"UNKNOWN", "unrecognized", s})
	}
	rows = append(rows, row{"SIMPLE", "ALL", "FirstMatch(Using filesort); Impossible WHERE noticed after reading const tables; Using index condition"}, row{"DEPENDENT UNION", "ref", "Backward index scan; Unknown flag; Using index for group-by"})
	common.Config.ExplainWarnSelectType = []string{"SIMPLE"}
	common.Config.ExplainWarnAccessType = []string{"ALL", "ref"}
	common.Config.ExplainWarnExtra = []string{"Using filesort", "Using index"}
	single := [][]term{}
	for _, r := range rows {
		single = append(single, translate([]row{r}))
	}
	if err := json.NewEncoder(os.Stdout).Encode(map[string]interface{}{"rows": rows, "perRow": single, "combined": translate(rows)}); err != nil {
		panic(err)
	}
}
