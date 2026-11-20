<?php

namespace App\Email;

use App\Models\User;

class LocalEnvelopeAuthenticator
{
    // Fixed ordering and flags form the wire signing contract. Sign the raw Subject.
    public function canonical(array $envelope): string
    {
        return json_encode([
            'from' => $envelope['from'], 'to' => $envelope['to'],
            'message_id' => $envelope['message_id'], 'subject' => $envelope['subject'],
            'body' => $envelope['body'], 'attachments' => array_map(function (array $a): array {
                $bytes = base64_decode($a['content_base64'], true);

                return ['filename' => $a['filename'], 'mime_type' => $a['mime_type'],
                    'decoded_size' => strlen($bytes), 'content_digest' => hash('sha256', $bytes)];
            }, $envelope['attachments']),
            'auto_submitted' => $envelope['auto_submitted'], 'precedence' => $envelope['precedence'],
            'reply_to' => $envelope['reply_to'], 'return_path' => $envelope['return_path'],
            'timestamp' => $envelope['auth']['timestamp'], 'nonce' => $envelope['auth']['nonce'],
        ], JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES | JSON_THROW_ON_ERROR);
    }

    public function authenticate(array $envelope, bool $signed): ?User
    {
        if (! $signed) {
            if (array_key_exists('auth', $envelope)) {
                throw new EmailRejection('authentication');
            }

            return null;
        }
        $auth = $envelope['auth'] ?? null;
        $key = config('email_commands.trust_keys')[$envelope['from']] ?? null;
        if (! app()->environment(['local', 'testing']) || ! is_string($key) || strlen($key) < 32
            || ! is_array($auth) || count($auth) !== 3
            || ! isset($auth['timestamp'], $auth['nonce'], $auth['signature'])
            || ! is_int($auth['timestamp']) || abs(now()->timestamp - $auth['timestamp']) > config('email_commands.signature_ttl')
            || ! is_string($auth['nonce']) || ! preg_match('/\A[a-f0-9]{32,64}\z/D', $auth['nonce'])
            || ! is_string($auth['signature']) || ! preg_match('/\A[a-f0-9]{64}\z/D', $auth['signature'])
            || ! hash_equals(hash_hmac('sha256', $this->canonical($envelope), $key), $auth['signature'])) {
            throw new EmailRejection('authentication');
        }
        // Called inside the admission transaction: role/activity cannot change mid-command.
        $user = User::query()->where('email', $envelope['from'])->where('is_active', true)->lockForUpdate()->first();
        if (! $user || ! in_array($user->role, ['administrator', 'teacher', 'student'], true)) {
            throw new EmailRejection('authentication');
        }

        return $user;
    }
}
