"""Rebuild one offline parity ledger with the pinned SOAR binary and one packaged Java CLI."""
import argparse
import subprocess
import sys
from pathlib import Path
from oracle_rewrites import ARCHIVE, BINARY, sha

HERE = Path(__file__).resolve().parent


def replay(archive, soar, jar, java, output):
    archive, soar, jar, output = (p.resolve() for p in (archive, soar, jar, output))
    if sha(archive) != ARCHIVE or sha(soar) != BINARY:
        raise ValueError("unrecognized SOAR source or binary")
    # Never overwrite a partial run or historical reference under the parity directory.
    output.mkdir(exist_ok=False)
    controls = output/'balance-controls'
    controls.mkdir()
    def run(script, *args, save=None):
        cmd = [sys.executable, str(HERE/script), *map(str,args), '--java', java]
        if save is None:
            subprocess.run(cmd, check=True)
        else:
            with save.open('x') as sink:
                subprocess.run(cmd, stdout=sink, check=True)
    corpus, rewrites = output/'diagnostics.json', output/'rewrites.json'
    run('oracle.py', archive, soar, jar, '--rule-policy', '--output', corpus)
    run('oracle_rewrites.py', archive, soar, jar, '--output', rewrites)
    run('audit_rewrite_residuals.py', archive, soar, jar, rewrites, save=controls/'rewrite-residuals.json')
    run('audit_statement_diagnostics.py', archive, soar, jar, '--require-match', save=controls/'statement-diagnostics.json')
    run('audit_statement_diagnostics.py', archive, soar, jar, '--corpus', 'rewrite-inputs', '--require-match', save=controls/'rewrite-input-diagnostics.json')
    run('audit_statement_diagnostics.py', archive, soar, jar, '--corpus', 'index-inputs', '--require-match', save=controls/'index-input-diagnostics.json')
    run('direct/audit_common_index.py', archive, jar, save=controls/'index-common-ddl.json')
    run('check_diagnostic_pairs.py', soar, jar, save=controls/'diagnostic-pairs.json')
    run('check_literal_callbacks.py', soar, jar, save=controls/'literal-callbacks.json')
    for suite in ('thresholds','unmasked'):
        run('check_scope_controls.py', soar, jar, '--'+suite, save=controls/(suite+'.json'))
    run('check_rewrite_lifecycle.py', soar, jar, save=controls/'rewrite-lifecycle.json')
    run('check_rewrite_controls.py', soar, jar, controls/'single-rewrites.json')
    for v in ('8.0.20','8.0.44'):
        run('verify_fixed_projection.py', HERE/'dual-mysql'/f'{v}-upstream-projected.json', jar,
            save=controls/f'projection-{v}.json')
    run('verify_name_history.py', jar, save=controls/'name-history.json')
    run('acceptance_balance.py', corpus, rewrites, jar, output/'acceptance-balance.json',
        '--controls', controls, '--projections', controls, '--name-history', controls/'name-history.json',
        '--noenv-index', '--ordered-targets', '--direct-group', '--conflicts', '--ignore-blacklist', '--plan-screen', '--glossary', '--session-transcripts', '--index-format', '--index-format-oracle', soar, '--index-names', '--index-sampling', '--index-width', '--index-coverage', '--index-candidates', '--index-inventory', '--scratch-errors', '--parser-dispatch', '--step-order', '--ddl-policy', '--session-observations', '--explain-failures', '--text-routes', '--metadata-callbacks', '--group-key-callback', '--comparison-domains')

    from audit_release_rows import audit_rows
    import json
    (output/'release-rows.json').write_text(json.dumps(audit_rows(output),ensure_ascii=False,indent=1)+"\n")


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('archive','soar','jar','output'):
        parser.add_argument(name, type=Path)
    parser.add_argument('--java', default='java')
    replay(**vars(parser.parse_args()))
