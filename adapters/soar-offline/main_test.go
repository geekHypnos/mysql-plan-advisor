package main

import (
	"strings"
	"testing"
)

func TestAudit(t *testing.T) {
	a := audit("SELECT * FROM t WHERE name LIKE '%private-value'")
	if a.Status != "OK" {
		t.Fatal(a.Status)
	}
	found := false
	for _, f := range a.Findings {
		if f.Code == "COL.001" {
			found = true
		}
		if strings.Contains(f.Code+f.Level, "private-value") {
			t.Fatal("leak")
		}
	}
	if !found {
		t.Fatal(a.Findings)
	}
	for _, s := range []string{"", "select 1; select 2", "not a valid statement ???"} {
		if audit(s).Status == "OK" {
			t.Fatal("accepted invalid input")
		}
	}
}

func TestRewritePreview(t *testing.T) {
	cases := []struct{ sql, rule, status, candidate string }{
		{"select * from t where (id=1)", "rmparenthesis", "UNVERIFIED_PREVIEW", "select * from t where id = 1"},
		{"select * from t", "star2columns", "NEEDS_SCHEMA", ""},
		{"select 1; select 2", "standard", "EXPECTED_SINGLE_STATEMENT", ""},
		{"select 1", "or2union", "UPSTREAM_NOOP", ""},
		{"select 1", "unknown", "UNKNOWN_RULE", ""},
	}
	for _, c := range cases {
		r := preview(c.sql, c.rule)
		if r.Status != c.status || r.Candidate != c.candidate {
			t.Fatal(c.rule, r.Status, r.Candidate)
		}
	}
}
