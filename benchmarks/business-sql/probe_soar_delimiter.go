// Standalone offline probe. Link only against the pinned SOAR GOPATH checkout.
package main

import (
	"fmt"
	"github.com/XiaoMi/soar/advisor"
	"os"
)

func main() {
	for _, p := range []struct{ name, positive, control string }{
		{"USE", "use sakila\n\t\tselect * from film", "USE d;"},
		{"SHOW DATABASES", "show databases", "SHOW DATABASES;"},
	} {
		a, _ := advisor.NewQuery4Audit(p.positive)
		b, _ := advisor.NewQuery4Audit(p.control)
		x, y := a.RuleAddDelimiter().Item, b.RuleAddDelimiter().Item
		fmt.Printf("%s,%s,%s\n", p.name, x, y)
		if x != "LIT.004" || y != "OK" {
			os.Exit(1)
		}
	}
}
