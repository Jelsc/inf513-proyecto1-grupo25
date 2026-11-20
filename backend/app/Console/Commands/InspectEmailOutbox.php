<?php

namespace App\Console\Commands;

use Illuminate\Console\Command;
use Illuminate\Support\Facades\DB;
use Throwable;

class InspectEmailOutbox extends Command
{
    protected $signature = 'p1:email-outbox {--show-body : Include protected response content} {--audit : Show metadata-only audit instead}';

    protected $description = 'Inspect the last 20 local outbox/audit records in local/testing only';

    public function handle(): int
    {
        if (! app()->environment(['local', 'testing'])) {
            $this->error('La inspección está restringida al entorno local.');

            return self::FAILURE;
        }
        try {
            if ($this->option('audit')) {
                $rows = DB::table('email_audit_events')->orderByDesc('id')->limit(20)->get();
            } else {
                $columns = ['id', 'message_id', 'status', 'attempts', 'available_at'];
                if ($this->option('show-body')) {
                    $columns[] = 'body';
                }
                $rows = DB::table('email_outbox')->leftJoin('email_outbox_attachments', 'email_outbox.id', '=', 'email_outbox_attachments.outbox_id')
                    ->orderByDesc('email_outbox.created_at')->orderBy('email_outbox.id')->limit(20)
                    ->get([...array_map(fn (string $column) => 'email_outbox.'.$column, $columns),
                        'email_outbox_attachments.filename as attachment_filename', 'email_outbox_attachments.mime_type as attachment_mime_type',
                        'email_outbox_attachments.size_bytes as attachment_size_bytes', 'email_outbox_attachments.sha256 as attachment_sha256']);
            }
            // JSON escaping avoids control sequences/markup execution in terminal output.
            $this->line(json_encode($rows, JSON_THROW_ON_ERROR));

            return self::SUCCESS;
        } catch (Throwable) {
            $this->error('No se pudo consultar el registro local.');

            return self::FAILURE;
        }
    }
}
