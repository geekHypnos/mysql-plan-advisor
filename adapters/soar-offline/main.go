// Single-request adapter for pinned SOAR. SQL is stdin data, never a CLI flag or filename.
package main

import (
	"encoding/json"
	"io"
	"os"
	"sort"
	"strings"
	"unicode/utf8"

	"github.com/XiaoMi/soar/advisor"
	"github.com/XiaoMi/soar/ast"
	"github.com/XiaoMi/soar/common"
)

const revision = "c12ae96ca63adac5eda38ca07b6d0fdf33a8552b"
const maxSQL = 64 * 1024

type finding struct {
	Code     string `json:"code"`
	Level    string `json:"level"`
	Position int    `json:"upstreamPosition"`
}
type response struct {
	Revision string    `json:"revision"`
	Status   string    `json:"status"`
	Findings []finding `json:"findings"`
}

func result(status string) response { return response{revision, status, []finding{}} }
func audit(sql string) (out response) {
	defer func() {
		if recover() != nil {
			out = result("ENGINE_ERROR")
		}
	}()
	if !utf8.ValidString(sql) || strings.TrimSpace(sql) == "" || len(sql) > maxSQL {
		return result("INVALID_INPUT")
	}
	// Do not read config files, create DB connectors, or initialize file logging.
	common.Log.SetLevel(-1)
	common.Config.OnlineDSN.Disable = true
	common.Config.TestDSN.Disable = true
	q, err := advisor.NewQuery4Audit(sql)
	if err != nil {
		return result("PARSE_REJECTED")
	}
	if len(q.TiStmt) != 1 {
		return result("EXPECTED_SINGLE_STATEMENT")
	}
	hits := map[string]advisor.Rule{}
	for key, rule := range advisor.HeuristicRules {
		if key == "OK" || advisor.IsIgnoreRule(key) {
			continue
		}
		hit := rule.Func(q)
		if hit.Item == key {
			hits[key] = hit
		}
	}
	out = result("OK")
	for _, hit := range advisor.MergeConflictHeuristicRules(hits) {
		out.Findings = append(out.Findings, finding{hit.Item, hit.Severity, hit.Position})
	}
	sort.Slice(out.Findings, func(i, j int) bool { return out.Findings[i].Code < out.Findings[j].Code })
	return
}

type rewriteResponse struct {
	Revision  string `json:"revision"`
	Status    string `json:"status"`
	Candidate string `json:"candidate,omitempty"`
}

func preview(sql, name string) (out rewriteResponse) {
	out.Revision = revision
	defer func() {
		if recover() != nil {
			out = rewriteResponse{revision, "ENGINE_ERROR", ""}
		}
	}()
	if !utf8.ValidString(sql) || strings.TrimSpace(sql) == "" || len(sql) > maxSQL {
		out.Status = "INVALID_INPUT"
		return
	}
	common.Log.SetLevel(-1)
	common.Config.OnlineDSN.Disable = true
	common.Config.TestDSN.Disable = true
	q, err := advisor.NewQuery4Audit(sql)
	if err != nil {
		out.Status = "PARSE_REJECTED"
		return
	}
	if len(q.TiStmt) != 1 {
		out.Status = "EXPECTED_SINGLE_STATEMENT"
		return
	}
	for _, r := range ast.RewriteRules {
		if r.Name != name {
			continue
		}
		switch name {
		case "star2columns", "insertcolumns", "sub2join":
			out.Status = "NEEDS_SCHEMA"
			return
		case "innull", "join2sub", "or2union":
			out.Status = "UPSTREAM_NOOP"
			return
		case "mergealter":
			out.Status = "NEEDS_ORDERED_BATCH"
			return
		}
		rw := ast.NewRewrite(sql)
		if rw == nil {
			out.Status = "PARSE_REJECTED"
			return
		}
		r.Func(rw)
		if rw.NewSQL == "" || rw.NewSQL == sql {
			out.Status = "UNCHANGED"
			return
		}
		if len(rw.NewSQL) > maxSQL {
			out.Status = "OUTPUT_LIMIT"
			return
		}
		out.Status = "UNVERIFIED_PREVIEW"
		out.Candidate = rw.NewSQL
		return
	}
	out.Status = "UNKNOWN_RULE"
	return
}
func main() {
	data, err := io.ReadAll(io.LimitReader(os.Stdin, maxSQL+1))
	var out any = result("INVALID_INPUT")
	if err == nil && len(os.Args) == 3 && os.Args[1] == "rewrite" {
		out = preview(string(data), os.Args[2])
	} else if err == nil && len(os.Args) == 1 {
		out = audit(string(data))
	}
	if err = json.NewEncoder(os.Stdout).Encode(out); err != nil {
		os.Exit(1)
	}
}
