<?php

namespace App\Email;

use JsonException;

class JsonIngress
{
    public function decode(string $json): array
    {
        if (strlen($json) > config('email_commands.max_message_bytes') || ! mb_check_encoding($json, 'UTF-8')) {
            throw new EmailRejection('message_size');
        }
        try {
            $data = json_decode($json, true, 12, JSON_THROW_ON_ERROR);
        } catch (JsonException) {
            throw new EmailRejection('envelope');
        }
        $required = ['from', 'to', 'message_id', 'subject'];
        $allowed = [...$required, 'body', 'attachments', 'auto_submitted', 'precedence', 'reply_to', 'return_path', 'auth'];
        if (! is_array($data) || array_is_list($data) || array_diff($required, array_keys($data))
            || array_diff(array_keys($data), $allowed)) {
            throw new EmailRejection('envelope');
        }
        if (strlen($json) > config('email_commands.max_regular_message_bytes')
            && (! array_key_exists('attachments', $data) || $data['attachments'] === [])) {
            throw new EmailRejection('message_size');
        }
        foreach (['from', 'to', 'message_id', 'subject', 'body', 'auto_submitted', 'precedence', 'reply_to', 'return_path'] as $field) {
            if (array_key_exists($field, $data) && (! is_string($data[$field]) || ! mb_check_encoding($data[$field], 'UTF-8'))) {
                throw new EmailRejection('headers');
            }
            if ($field !== 'body' && isset($data[$field]) && preg_match('/[\x00-\x1f\x7f]/', $data[$field])) {
                throw new EmailRejection('headers');
            }
        }
        foreach (['from', 'to'] as $field) {
            if (! is_string($data[$field]) || strlen($data[$field]) > 254
                || ! filter_var($data[$field], FILTER_VALIDATE_EMAIL)
                || ! preg_match('/\A[A-Za-z0-9.!#$%&\x27*+\/=?^_`{|}~-]+@[A-Za-z0-9.-]+\z/D', $data[$field])) {
                throw new EmailRejection('address');
            }
            $data[$field] = strtolower($data[$field]);
        }
        if (! is_string($data['message_id']) || ! preg_match('/\A<[A-Za-z0-9._+-]{1,100}@[A-Za-z0-9.-]{1,100}>\z/D', $data['message_id'])
            || ! is_string($data['subject']) || strlen($data['subject']) > config('email_commands.max_subject_bytes')) {
            throw new EmailRejection('headers');
        }
        if (array_key_exists('attachments', $data) && (! is_array($data['attachments']) || ! array_is_list($data['attachments']))) {
            throw new EmailRejection('attachments');
        }
        $data['attachments'] ??= [];
        if (! is_array($data['attachments']) || ! array_is_list($data['attachments']) || count($data['attachments']) > 1) {
            throw new EmailRejection('attachments');
        }
        if ($data['attachments'] !== []) {
            $attachment = $data['attachments'][0];
            if (! app()->environment(['local', 'testing']) || ! is_array($attachment) || array_is_list($attachment)
                || count($attachment) !== 3 || array_diff(array_keys($attachment), ['filename', 'mime_type', 'content_base64'])
                || ! is_string($attachment['filename'] ?? null) || ! preg_match('/\A[^\/\\\\.][^\/\\\\]*\.(?:pdf|doc|docx)\z/iD', $attachment['filename'])
                || strlen($attachment['filename']) > 255 || str_contains($attachment['filename'], '..') || preg_match('/[\x00-\x1f\x7f]/', $attachment['filename'])
                || ! is_string($attachment['mime_type'] ?? null) || ! in_array($attachment['mime_type'], ['application/pdf', 'application/msword', 'application/vnd.openxmlformats-officedocument.wordprocessingml.document'], true)
                || ! in_array([strtolower(pathinfo($attachment['filename'], PATHINFO_EXTENSION)), $attachment['mime_type']], [
                    ['pdf', 'application/pdf'], ['doc', 'application/msword'],
                    ['docx', 'application/vnd.openxmlformats-officedocument.wordprocessingml.document'],
                ], true)
                || ! is_string($attachment['content_base64'] ?? null) || strlen($attachment['content_base64']) > 6990508) {
                throw new EmailRejection('attachments');
            }
            $decoded = base64_decode($attachment['content_base64'], true);
            if ($decoded === false || base64_encode($decoded) !== $attachment['content_base64'] || strlen($decoded) === 0
                || strlen($decoded) > config('email_commands.max_attachment_bytes')) {
                throw new EmailRejection('attachments');
            }
        }
        $data += ['body' => '', 'attachments' => [], 'auto_submitted' => 'no', 'precedence' => '', 'reply_to' => $data['from'], 'return_path' => $data['from']];
        if ($data['to'] !== strtolower(config('email_commands.recipient')) || $data['from'] === $data['to']
            || ! in_array(explode('@', $data['from'])[1], config('email_commands.origin_domains'), true)
            || $data['reply_to'] !== $data['from'] || $data['return_path'] !== $data['from']) {
            throw new EmailRejection('origin');
        }
        if (strtolower($data['auto_submitted']) !== 'no'
            || ! in_array(strtolower($data['precedence']), ['', 'normal'], true)
            || preg_match('/(?:no[._-]?reply|mailer-daemon|postmaster)/i', explode('@', $data['from'])[0])) {
            throw new EmailRejection('loop');
        }

        return $data;
    }

    public function subject(array $envelope): string
    {
        $subject = $envelope['subject'];
        if (str_contains($subject, '=?')) {
            // PHP iconv is present in the official runtime; strict RFC 2047 decoding.
            $subject = @iconv_mime_decode($subject, ICONV_MIME_DECODE_STRICT, 'UTF-8');
            if ($subject === false || str_contains($subject, '=?')) {
                throw new EmailRejection('mime_subject');
            }
        }

        return $subject;
    }
}
