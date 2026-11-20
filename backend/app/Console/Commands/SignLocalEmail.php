<?php

namespace App\Console\Commands;

use App\Email\JsonIngress;
use App\Email\LocalEnvelopeAuthenticator;
use Illuminate\Console\Command;
use Throwable;

class SignLocalEmail extends Command
{
    protected $signature = 'p1:email-sign-local';

    protected $description = 'Sign a stdin fixture using an explicitly configured local per-sender key';

    public function handle(JsonIngress $ingress, LocalEnvelopeAuthenticator $authenticator): int
    {
        if (! app()->environment(['local', 'testing'])) {
            $this->error('La firma de pruebas está restringida al entorno local.');

            return self::FAILURE;
        }
        try {
            $envelope = $ingress->decode(stream_get_contents(STDIN, config('email_commands.max_message_bytes') + 1));
            $key = config('email_commands.trust_keys')[$envelope['from']] ?? null;
            if (isset($envelope['auth']) || ! is_string($key) || strlen($key) < 32) {
                throw new \RuntimeException;
            }
            $envelope['auth'] = ['timestamp' => now()->timestamp, 'nonce' => bin2hex(random_bytes(16)), 'signature' => ''];
            $envelope['auth']['signature'] = hash_hmac('sha256', $authenticator->canonical($envelope), $key);
            $json = json_encode($envelope, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES | JSON_THROW_ON_ERROR);
            if (strlen($json) > config('email_commands.max_message_bytes')) {
                throw new \RuntimeException;
            }
            $this->line($json);

            return self::SUCCESS;
        } catch (Throwable) {
            $this->error('No se pudo firmar el mensaje de prueba. Revise el formato y la configuración local.');

            return self::FAILURE;
        }
    }
}
