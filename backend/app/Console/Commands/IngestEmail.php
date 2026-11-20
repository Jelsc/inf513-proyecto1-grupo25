<?php

namespace App\Console\Commands;

use App\Email\EmailProcessor;
use Illuminate\Console\Command;
use Throwable;

class IngestEmail extends Command
{
    protected $signature = 'p1:email-ingest {--signed-local : Verify a development HMAC identity}';

    protected $description = 'Read one bounded JSON email fixture from stdin (no external mail)';

    public function handle(EmailProcessor $processor): int
    {
        try {
            $input = stream_get_contents(STDIN, config('email_commands.max_message_bytes') + 1);
            $result = $processor->ingest($input, (bool) $this->option('signed-local'));
            $this->line(json_encode($result, JSON_THROW_ON_ERROR));

            return $result['status'] === 'rejected' ? self::FAILURE : self::SUCCESS;
        } catch (Throwable) {
            $this->error('Servicio no disponible. Consulte el registro protegido de P1.');

            return self::FAILURE;
        }
    }
}
