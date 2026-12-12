<?php
// Only copied into the private, throwaway QA installation by run.py.
define('DB_NAME', getenv('QA_SCHEMA'));
define('DB_USER', 'root');
define('DB_PASSWORD', getenv('MYSQL_PWD'));
define('DB_HOST', '127.0.0.1:'.getenv('QA_PORT'));
define('DB_CHARSET', 'utf8');
define('DB_COLLATE', '');
define('WP_HOME', 'http://localhost');
define('WP_SITEURL', WP_HOME);
define('DISABLE_WP_CRON', true);
define('WP_HTTP_BLOCK_EXTERNAL', true);
define('Q1560_ONE_IN', (int)getenv('QA_SAMPLE'));
define('Q1560_SELECTED_LOG', getenv('QA_SELECTED_LOG'));
define('Q1560_LOG', getenv('QA_LOG'));
$table_prefix = 'wp_';
if (!defined('ABSPATH')) define('ABSPATH', dirname(__FILE__).'/');
require_once ABSPATH.'wp-settings.php';
