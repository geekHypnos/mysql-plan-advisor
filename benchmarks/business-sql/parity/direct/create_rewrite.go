// Call the registered implementation directly. Fixed SOAR's CLI diverts CREATE
// into the batch dispatcher and may print nothing for these three rules.
package main

import (
	"encoding/json"
	"github.com/XiaoMi/soar/ast"
	"os"
)

func main() {
	if len(os.Args) != 3 {
		panic("expected rule and statement")
	}
	rw := ast.NewRewrite(os.Args[2])
	if rw == nil {
		panic("unexpected parser rejection")
	}
	switch os.Args[1] {
	case "innodb":
		rw = rw.RewriteInnoDB()
	case "autoincrement":
		rw = rw.RewriteAutoIncrement()
	case "intwidth":
		rw = rw.RewriteIntWidth()
	default:
		panic("unknown fixture rule")
	}
	if err := json.NewEncoder(os.Stdout).Encode(rw.NewSQL); err != nil {
		panic(err)
	}
}
