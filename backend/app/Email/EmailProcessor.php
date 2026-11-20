<?php

namespace App\Email;

use Illuminate\Support\Facades\DB;
use Illuminate\Support\Facades\Storage;
use Illuminate\Support\Str;
use Symfony\Component\HttpKernel\Exception\HttpExceptionInterface;
use Throwable;

class EmailProcessor
{
    public function __construct(
        private JsonIngress $ingress,
        private LocalEnvelopeAuthenticator $authenticator,
        private CommandParser $parser,
        private CommandRegistry $registry,
        private EmailAudit $audit,
    ) {}

    public function ingest(string $json, bool $signed = false): array
    {
        $id = (string) Str::uuid();
        $trackedFiles = [];
        try {
            $envelope = $this->ingress->decode($json);

            return DB::transaction(function () use ($envelope, $signed, $id, &$trackedFiles): array {
                DB::table('email_admission')->where('id', 1)->lockForUpdate()->firstOrFail();
                $actor = $this->authenticator->authenticate($envelope, $signed);
                if ($envelope['attachments'] !== [] && ! $signed) {
                    throw new EmailRejection('authentication');
                }
                $key = hash('sha256', json_encode([$signed, $envelope['from'], $envelope['to'], $envelope['message_id']]));
                $fingerprint = hash('sha256', json_encode([$envelope['subject'], $envelope['body'], $envelope['attachments']]));
                $existing = DB::table('email_messages')->where('envelope_key', $key)->first();
                if ($existing) {
                    if (! hash_equals($existing->fingerprint, $fingerprint)) {
                        throw new EmailRejection('message_conflict');
                    }
                    $this->audit->record($existing->id, 'duplicate');

                    return ['id' => $existing->id, 'status' => 'duplicate', 'result_code' => $existing->result_code];
                }
                $nonce = $signed ? hash('sha256', $envelope['from'].':'.$envelope['auth']['nonce']) : null;
                if ($nonce && DB::table('email_messages')->where('auth_nonce_hash', $nonce)->exists()) {
                    throw new EmailRejection('replay');
                }
                $sender = hash('sha256', $envelope['from']);
                if (DB::table('email_messages')->where('sender_hash', $sender)->where('created_at', '>=', now()->startOfHour())->count() >= config('email_commands.sender_hour_limit')) {
                    throw new EmailRejection('rate_limit');
                }
                if (DB::table('email_outbox')->where('status', 'pending')->count() >= config('email_commands.max_pending')) {
                    throw new EmailRejection('queue_full');
                }
                DB::table('email_messages')->insert([
                    'id' => $id, 'envelope_key' => $key, 'fingerprint' => $fingerprint,
                    'sender_hash' => $sender, 'auth_nonce_hash' => $nonce, 'actor_id' => $actor?->id,
                    'status' => 'processing', 'result_code' => 'processing', 'created_at' => now(),
                ]);
                $command = null;
                $outboxAttachment = null;
                try {
                    [$command, $parameters] = $this->parser->parse($this->ingress->subject($envelope));
                    // Savepoint rolls back business work even if a DB exception is rendered as a safe error.
                    $text = DB::transaction(function () use ($command, $parameters, $actor, $envelope, &$trackedFiles, &$outboxAttachment): string {
                        return $this->registry->execute($command, $parameters, $actor, $envelope['attachments'], function (string $disk, string $path) use (&$trackedFiles): void {
                            $trackedFiles[] = [$disk, $path];
                        }, $outboxAttachment);
                    });
                    $code = 'ok';
                    $status = 'completed';
                } catch (EmailRejection $exception) {
                    $this->cleanup($trackedFiles);
                    $trackedFiles = [];
                    $code = $exception->reason;
                    $status = 'error';
                    $text = match ($code) {
                        'forbidden' => 'Acceso denegado. Este comando requiere autenticación y permisos.',
                        'unknown_command' => 'Comando no reconocido. Consulte AYUDA[].',
                        default => 'Comando inválido. Revise la sintaxis y los parámetros con AYUDA[].',
                    };
                } catch (Throwable $exception) {
                    $this->cleanup($trackedFiles);
                    $trackedFiles = [];
                    $notFound = $exception instanceof HttpExceptionInterface && $exception->getStatusCode() === 404;
                    $forbidden = $exception instanceof HttpExceptionInterface && $exception->getStatusCode() === 403;
                    $code = $notFound ? 'not_found' : ($forbidden ? 'forbidden' : 'internal_error');
                    $status = 'error';
                    $text = match (true) {
                        $notFound => 'No se encontró el recurso solicitado o no está publicado.',
                        $forbidden => 'Acceso denegado. No puede modificar este registro.',
                        default => 'No se pudo procesar el comando. Contacte al administrador con el identificador de referencia.',
                    };
                    $this->audit->record($id, $code, $exception);
                }
                DB::table('email_messages')->where('id', $id)->update(['command' => $command, 'status' => $status, 'result_code' => $code]);
                $outboxId = (string) Str::uuid();
                DB::table('email_outbox')->insert([
                    'id' => $outboxId, 'message_id' => $id, 'recipient' => $envelope['from'],
                    'body' => ($status === 'completed' ? 'Éxito' : 'Error')."\nReferencia: {$id}\n".mb_strcut($text, 0, 20000, 'UTF-8'),
                    'status' => 'pending', 'attempts' => 0, 'available_at' => now(), 'created_at' => now(),
                ]);
                if ($status === 'completed' && $outboxAttachment !== null) {
                    DB::table('email_outbox_attachments')->insert(['outbox_id' => $outboxId, 'academic_product_file_id' => $outboxAttachment['file_id'],
                        'filename' => $outboxAttachment['filename'], 'mime_type' => $outboxAttachment['mime_type'],
                        'size_bytes' => $outboxAttachment['size_bytes'], 'sha256' => $outboxAttachment['sha256']]);
                }
                $this->audit->record($id, $code);

                return ['id' => $id, 'status' => $status, 'result_code' => $code];
            }, 3);
        } catch (EmailRejection $exception) {
            $this->cleanup($trackedFiles);
            $this->audit->record($id, $exception->reason);

            return ['id' => $id, 'status' => 'rejected', 'result_code' => 'rejected'];
        } catch (Throwable $exception) {
            $this->cleanup($trackedFiles);
            $this->audit->record($id, 'ingress_failure', $exception);

            return ['id' => $id, 'status' => 'rejected', 'result_code' => 'unavailable'];
        }
    }

    private function cleanup(array $trackedFiles): void
    {
        foreach ($trackedFiles as [$disk, $path]) {
            try {
                Storage::disk($disk)->delete($path);
            } catch (Throwable $exception) {
                report($exception);
            }
        }
    }
}
