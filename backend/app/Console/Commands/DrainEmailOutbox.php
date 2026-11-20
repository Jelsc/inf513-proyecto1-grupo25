<?php

namespace App\Console\Commands;

use App\Email\OutboxDrainer;
use Illuminate\Console\Command;
use Throwable;

class DrainEmailOutbox extends Command
{
    protected $signature = 'p1:email-drain {--limit=20}';

    protected $description = 'Deliver up to 100 due replies to the durable local sink, never SMTP';

    public function handle(OutboxDrainer $drainer): int
    {
        if (! app()->environment(['local', 'testing']) || ! preg_match('/\A[1-9][0-9]{0,2}\z/D', (string) $this->option('limit')) || (int) $this->option('limit') > 100) {
            $this->error('Se requiere entorno local y un límite entre 1 y 100.');

            return self::FAILURE;
        }
        try {
            $this->info('Respuestas procesadas: '.$drainer->drain((int) $this->option('limit')));

            return self::SUCCESS;
        } catch (Throwable) {
            $this->error('No se pudo procesar la cola local.');

            return self::FAILURE;
        }
    }
}
