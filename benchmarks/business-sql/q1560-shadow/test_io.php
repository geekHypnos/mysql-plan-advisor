<?php
// Deterministic filesystem faults at the actual stream/write boundary.
class BrokenLog {
    public $context;
    private $first=true;
    function url_stat($p,$flags) {return array('mode'=>0100600,2=>0100600);}
    function stream_open($p,$m,$o,&$path) {return true;}
    function stream_lock($op) {return true;}
    function stream_seek($offset,$whence) {return true;}
    function stream_tell() {return 0;}
    function stream_write($data) {
        if (getenv('QA_FAULT') === 'throw') throw new Exception('injected backend failure');
        if ($this->first) {$this->first=false; return 3;}
        return 0;
    }
    function stream_truncate($len) {return true;}
    function stream_flush() {return true;}
}
stream_wrapper_register('broken','BrokenLog');
require __DIR__.'/test_request.php';
echo "request OK\n";
