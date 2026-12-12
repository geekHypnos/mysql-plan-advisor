// Probe the fixed batch callback, not the final CLI's parser/dispatch.
package main

import (
	"encoding/json"
	"os"

	"github.com/XiaoMi/soar/ast"
)

func main() {
	var statements []string
	if err := json.NewDecoder(os.Stdin).Decode(&statements); err != nil {
		panic(err)
	}
	singles := make([]map[string]string, len(statements))
	for i, sql := range statements {
		singles[i] = ast.MergeAlterTables(sql)
	}
	if err := json.NewEncoder(os.Stdout).Encode(struct {
		Batch   map[string]string
		Singles []map[string]string
	}{ast.MergeAlterTables(statements...), singles}); err != nil {
		panic(err)
	}
}
