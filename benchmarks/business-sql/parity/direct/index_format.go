// Feed ordered proposals to the pinned formatter without a live or virtual database.
package main

import (
	"encoding/json"
	"github.com/XiaoMi/soar/advisor"
	"os"
)

func main() {
	var proposals advisor.IndexAdvises
	if err := json.NewDecoder(os.Stdin).Decode(&proposals); err != nil {
		panic(err)
	}
	type group struct{ Summary, DDL string }
	groups := map[string]group{}
	for key, rule := range proposals.Format() {
		groups[key] = group{rule.Summary, rule.Case}
	}
	if err := json.NewEncoder(os.Stdout).Encode(groups); err != nil {
		panic(err)
	}
}
