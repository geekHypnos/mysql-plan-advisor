// Read synthetic paired-format plans and print each private fixed callback's observations.
package main

import (
	"encoding/json"
	"github.com/XiaoMi/soar/advisor"
	"github.com/XiaoMi/soar/database"
	"os"
)

type Case struct {
	Selects, Accesses []string
	MaxRows           int
	MaxFiltered       float64
	Rows              []database.ExplainRow
	Plan              *database.ExplainJSON
}

func main() {
	var cases []Case
	if err := json.NewDecoder(os.Stdin).Decode(&cases); err != nil {
		panic(err)
	}
	enc := json.NewEncoder(os.Stdout)
	for _, c := range cases {
		e := database.ExplainInfo{ExplainRows: c.Rows}
		if c.Plan != nil {
			e.ExplainJSON = c.Plan
			e.ExplainFormat = database.JSONFormatExplain
		}
		if err := enc.Encode(advisor.ParityScreen(&e, c.Selects, c.Accesses, c.MaxRows, c.MaxFiltered)); err != nil {
			panic(err)
		}
	}
}
