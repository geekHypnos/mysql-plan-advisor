// Offline oracle for the pinned registry. Do not substitute the final CLI
// result for the callback: the dispatcher can discard or replace its code.
package main

import (
	"encoding/json"
	"github.com/XiaoMi/soar/advisor"
	"os"
)

type sample struct {
	Rule string
	SQL  string
}

func main() {
	var cases []sample
	if err := json.NewDecoder(os.Stdin).Decode(&cases); err != nil {
		panic(err)
	}
	out, err := os.OpenFile("callbacks.jsonl", os.O_CREATE|os.O_WRONLY|os.O_EXCL, 0600)
	if err != nil {
		panic(err)
	}
	defer out.Close()
	enc := json.NewEncoder(out)
	for _, c := range cases {
		rule, ok := advisor.HeuristicRules[c.Rule]
		if !ok || rule.Func == nil {
			panic(c.Rule)
		}
		q, err := advisor.NewQuery4Audit(c.SQL)
		if q == nil {
			panic(c.Rule)
		}
		hit := rule.Func(q)
		if err := enc.Encode(map[string]any{
			"requested": c.Rule, "code": hit.Item, "severity": hit.Severity, "position": hit.Position,
			"parseError": err != nil,
		}); err != nil {
			panic(err)
		}
	}
}
