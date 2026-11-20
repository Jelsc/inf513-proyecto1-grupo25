<?php

namespace App\Email;

use JsonException;

class CommandParser
{
    public function parse(string $subject): array
    {
        if (strlen($subject) > config('email_commands.max_subject_bytes')
            || ! mb_check_encoding($subject, 'UTF-8')
            || preg_match('/[\x00-\x1f\x7f]/', $subject)
            || ! preg_match('/\A\s*([A-Z][A-Z0-9_]{0,31})\s*(\[.*\])\s*\z/u', $subject, $matches)) {
            throw new EmailRejection('syntax');
        }
        if (! array_key_exists($matches[1], CommandRegistry::INVENTORY)) {
            throw new EmailRejection('unknown_command');
        }
        try {
            $parameters = json_decode($matches[2], true, 8, JSON_THROW_ON_ERROR);
        } catch (JsonException) {
            throw new EmailRejection('syntax');
        }
        [$minimum, $maximum] = array_slice(CommandRegistry::INVENTORY[$matches[1]], 0, 2);
        if (! is_array($parameters) || ! array_is_list($parameters)
            || count($parameters) < $minimum || count($parameters) > min($maximum, config('email_commands.max_parameters'))) {
            throw new EmailRejection('parameters');
        }
        foreach ($parameters as $parameter) {
            $limit = is_string($parameter) && str_starts_with(ltrim($parameter), '{') ? config('email_commands.max_parameter_bytes') : 512;
            if (! is_string($parameter) || strlen($parameter) > $limit
                || preg_match('/[\x00-\x1f\x7f]/', $parameter)) {
                throw new EmailRejection('parameters');
            }
        }

        return [$matches[1], $parameters];
    }
}
