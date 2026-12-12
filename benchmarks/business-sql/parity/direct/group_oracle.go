// Run against the pinned SOAR tree, not the CLI registry: this callback is unregistered.
package main

import (
	"fmt"
	"github.com/XiaoMi/soar/ast"
	"os"
)

func main() {
	for _, sql := range os.Args[1:] {
		fmt.Println(ast.NewRewrite(sql).RewriteGroupByConst().NewSQL)
	}
}
