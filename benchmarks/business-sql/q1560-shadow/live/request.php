<?php
if (PHP_SAPI !== 'cli') exit(1);
function check($ok, $reason) { if (!$ok) throw new Exception($reason); }
$_SERVER['HTTP_HOST']='localhost';
$_SERVER['SERVER_PROTOCOL']='HTTP/1.1';
$_SERVER['REQUEST_URI']='/';
$case=$argv[1];
if ($case === 'install') {
    define('WP_INSTALLING', true);
    function wp_new_blog_notification($a,$b,$c,$d) {} // never send installer mail
}
require getenv('QA_SITE').'/wp-load.php';
check($wp_version === '3.5.2', 'unexpected WordPress');
if ($case === 'install') {
    require_once ABSPATH.'wp-admin/includes/upgrade.php';
    $r=wp_install('QA', 'qa_admin', 'admin@example.invalid', false, '', 'local-fixture-only');
    check($r['user_id'] > 0 && is_blog_installed(), 'WordPress install failed');
    echo "installed\n"; exit;
}
if ($case === 'warmup') { echo "ready\n"; exit; }
function lookup(&$outputs) {
    global $wpdb;
    $u=get_userdata(830017);
    check(!$wpdb->last_error, 'lookup SQL error');
    if ($u === false) { $outputs[]=false; return; }
    check($u instanceof WP_User && $u->ID === 830017 && $u->user_login === 'qa_fixture', 'wrong user');
    $outputs[]=array('data'=>(array)$u->data, 'caps'=>$u->caps, 'roles'=>$u->roles);
}
function tid($db) { return (int)$db->get_var('SELECT CONNECTION_ID()'); }
$sql="INSERT INTO wp_users (ID,user_login,user_registered) VALUES (830017,'qa_fixture','2013-07-01 00:00:00')";
$a=tid($wpdb); $b=null; $out=array(); $start=$wpdb->num_queries;
lookup($out);
check($out === array(false), 'fixture must start absent');
if ($case === 'repeat') {
    lookup($out); lookup($out);
} else {
    if ($case === 'write') {
        check($wpdb->query($sql) === 1, 'local insert');
    } elseif ($case === 'concurrent') {
        // A remains open, after its miss. B has its own MySQL transaction/session.
        $w=new wpdb(DB_USER,DB_PASSWORD,DB_NAME,DB_HOST);
        $b=tid($w); check($b && $b !== $a, 'writer connection not independent');
        check($w->query('START TRANSACTION') !== false && $w->query($sql) === 1 &&
              $w->query('COMMIT') !== false, 'writer did not commit');
    } else throw new Exception('unknown case');
    lookup($out); lookup($out); // second successful call should use WP positive cache
}
echo json_encode(array('reader'=>$a, 'writer'=>$b, 'wp'=>$wp_version,'php'=>PHP_VERSION,
                       'selected'=>($wpdb instanceof Q1560_Shadow_Wpdb),'outputs'=>$out,'reader_workload_queries'=>$wpdb->num_queries-$start));
