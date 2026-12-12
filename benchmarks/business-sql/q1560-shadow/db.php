<?php
// Optional WordPress 3.5.2 wp-content/db.php drop-in. No persistent cache.
if (!defined('Q1560_ONE_IN') || !defined('Q1560_LOG') ||
    !is_int(Q1560_ONE_IN) || Q1560_ONE_IN < 1 || Q1560_ONE_IN > 65536 ||
    !is_string(Q1560_LOG)) return;

// One unbiased draw per request, independent of the application's PRNG.
function q1560_rng_failure($reason) {
    try { @error_log('Q1560_RNG_FAILED '.$reason); } catch (Exception $e) {} catch (Throwable $e) {}
    return false;
}
// Optional source argument for direct unit tests only; production call below always uses urandom.
function q1560_selected($one_in, $source='/dev/urandom') {
    if ($one_in === 1) return true;
    try {
        $fp = @fopen($source, 'rb');
        if (!$fp) return q1560_rng_failure('open');
        try {
            $limit = 65536 - (65536 % $one_in);
            do {
                $raw = @fread($fp, 2);
                if ($raw === false || strlen($raw) !== 2) return q1560_rng_failure('read');
                $v = unpack('nvalue', $raw);
            } while ($v['value'] >= $limit);
            return $v['value'] % $one_in === 0;
        } finally { @fclose($fp); }
    } catch (Exception $e) { return q1560_rng_failure('exception'); }
      catch (Throwable $e) { return q1560_rng_failure('exception'); }
}
if (!q1560_selected(Q1560_ONE_IN))
    return; // WP constructs the ordinary wpdb.

// Never create the target implicitly. Hold the append lock across write and flush.
function q1560_append($line) {
    return q1560_append_to(Q1560_LOG,$line);
}
function q1560_append_to($path,$line) {
    if (!@is_file($path)) return 'failed';
    $fp = @fopen($path, 'r+b');
    if (!$fp) return 'failed';
    try {
        if (!@flock($fp, LOCK_EX | LOCK_NB) || @fseek($fp, 0, SEEK_END) !== 0) return 'failed';
        $offset = @ftell($fp);
        $n = @fwrite($fp, $line);
        if ($n === false) return 'failed';
        if ($n !== strlen($line)) {
            if ($offset !== false) @ftruncate($fp,$offset); // best effort, still flag window
            return 'short';
        }
        if (!@fflush($fp)) return 'failed';
    } finally {
        $closed = @fclose($fp); // releases flock, including failure paths
    }
    return $closed ? 'ok' : 'failed';
}
// Request admission, before constructing wpdb or executing SQL, not at shutdown.
function q1560_count_admission() {
    try {
        if (defined('Q1560_SELECTED_LOG') && is_string(Q1560_SELECTED_LOG) &&
            realpath(Q1560_SELECTED_LOG) !== realpath(Q1560_LOG) &&
            q1560_append_to(Q1560_SELECTED_LOG, "S\n") === 'ok') return;
    } catch (Exception $e) {} catch (Throwable $e) {}
    try { @error_log('Q1560_COUNT_FAILED'); } catch (Exception $e) {} catch (Throwable $e) {}
}
q1560_count_admission();
// Independent PHP error-log receipt; never echo, retry SQL or change its result.
function q1560_emit($line, $append = 'q1560_append') {
    $start = microtime(true);
    try {
        $status = call_user_func($append, $line);
    } catch (Exception $e) { $status = 'failed'; }
      catch (Throwable $e) { $status = 'failed'; }
    $us = max(0, (int)round((microtime(true)-$start)*1000000));
    try {
        @error_log('Q1560_WRITE '.json_encode(array('status'=>$status, 'us'=>$us,
                                                    'sha256'=>hash('sha256',$line))));
    } catch (Exception $e) {} catch (Throwable $e) {}
}
class Q1560_Request_Counts {
    private $absent = array();
    private $n = 0, $z = 0, $s = 0, $c = 0;

    function invalidate() { $this->absent = array(); }
    function observe($sql, $users, $result) {
        // Conservative epoch boundary for DML, DDL, USE, transactions, CALL, etc.
        if (!preg_match('/^\s*SELECT\s/i', $sql)) { $this->invalidate(); return; }
        if (!$users || !preg_match(
            "~^\s*SELECT\s+\\*\s+FROM\s+([^\s]+)\s+WHERE\s+ID\s*=\s*(?:'([0-9]+)'|([0-9]+))\s*;?\s*\\z~i",
            $sql, $m) || $m[1] !== $users) return;
        ++$this->n;
        $id = ltrim(isset($m[3]) ? $m[3] : $m[2], '0');
        $key = $users . ':' . $id;
        if ($result === 0) {
            ++$this->z;
            if (isset($this->absent[$key])) ++$this->s;
            else {
                // Bound per-request memory; eviction only reduces measured savings.
                if (count($this->absent) >= 4096) $this->invalidate();
                $this->absent[$key] = true;
            }
        } else {
            if ($result === 1 && isset($this->absent[$key])) ++$this->c;
            unset($this->absent[$key]); // errors are not evidence of absence
        }
    }
    function __destruct() {
        // One line per completed sample, including requests with no Q1560.
        $line = json_encode(array('one_in'=>Q1560_ONE_IN, 'N'=>$this->n,
                                  'Z'=>$this->z, 'S'=>$this->s, 'C'=>$this->c));
        q1560_emit($line."\n");
    }
}
class Q1560_Shadow_Wpdb extends wpdb {
    private $shadow;
    function __construct($u,$p,$db,$host) {
        $this->shadow = new Q1560_Request_Counts();
        parent::__construct($u,$p,$db,$host);
    }
    function select($db,$dbh=null) {
        $this->shadow->invalidate();
        return parent::select($db,$dbh);
    }
    function set_blog_id($blog_id,$site_id=0) {
        $this->shadow->invalidate();
        return parent::set_blog_id($blog_id,$site_id);
    }
    function query($sql) {
        $before = $this->num_queries;
        $result = parent::query($sql);
        if ($this->num_queries > $before)
            $this->shadow->observe($this->last_query, $this->users, $result);
        return $result;
    }
}
$wpdb = new Q1560_Shadow_Wpdb(DB_USER, DB_PASSWORD, DB_NAME, DB_HOST);
