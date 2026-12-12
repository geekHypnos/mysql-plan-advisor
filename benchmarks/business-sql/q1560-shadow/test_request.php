<?php
// One invocation = one synthetic PHP request. No MySQL or WordPress installation.
class wpdb {
    public $users = 'wp_users', $num_queries = 0, $last_query = '', $answer = 0;
    public $calls = array(), $next_sql = null;
    function __construct($u,$p,$db,$host) {}
    function select($db,$dbh=null) { return 'selected'; }
    function set_blog_id($blog_id,$site_id=0) { return 11; }
    function query($sql) {
        $this->calls[] = $sql;
        $this->num_queries++;
        $this->last_query = $this->next_sql === null ? $sql : $this->next_sql;
        $this->next_sql = null;
        return $this->answer;
    }
}
foreach (array('DB_USER','DB_PASSWORD','DB_NAME','DB_HOST') as $k) define($k,'fixture');
define('Q1560_ONE_IN', intval($argv[2]));
if (getenv('QA_SELECTED_LOG')) define('Q1560_SELECTED_LOG', getenv('QA_SELECTED_LOG'));
define('Q1560_LOG', $argv[1]);
require __DIR__.'/db.php';
if (!isset($wpdb)) $wpdb = new wpdb('','','','');
function run_query($sql, $out) {
    global $wpdb;
    $wpdb->answer=$out;
    $before=$wpdb->num_queries;
    if ($wpdb->query($sql) !== $out || $wpdb->num_queries !== $before+1 ||
        end($wpdb->calls) !== $sql) throw new Exception('query behavior changed');
}
$q="SELECT * FROM wp_users WHERE ID = '17'";
switch ($argv[3]) {
case 'repeat':
    run_query($q,0);
    run_query("SELECT * FROM wp_users WHERE ID = 0017",0);
    run_query('SELECT * FROM wp_users WHERE ID = 19',0);
    run_query($q,0);
    break;
case 'write':
    run_query($q,0);
    run_query('INSERT INTO wp_users (ID) VALUES (17)',1);
    run_query($q,1);
    run_query($q,0);
    $wpdb->select('another');
    run_query($q,0);
    $wpdb->set_blog_id(7);
    run_query($q,0);
    break;
case 'wrong':
    run_query($q,0); run_query($q,1); run_query($q,0); run_query($q,0);
    break;
case 'errors':
    run_query($q,false); run_query($q,0);
    $wpdb->next_sql='SELECT 1'; run_query($q,1);
    run_query('SELECT * FROM other_users WHERE ID = 17',0);
    run_query($q,0);
    break;
case 'late':
    run_query($q,0);
    register_shutdown_function('run_query', $q, 0);
    break;
case 'empty': break;
default: throw new Exception('unknown fixture');
}
