<?php

namespace App\Console\Commands;

use App\Models\AcademicProductFile;
use Illuminate\Console\Command;
use Illuminate\Support\Facades\Storage;
use Throwable;

class ReconcileEmailAttachments extends Command
{
    protected $signature = 'p1:email-reconcile-attachments';

    protected $description = 'Remove orphaned email-import fixture files older than 24 hours (local/testing only)';

    public function handle(): int
    {
        if (! app()->environment(['local', 'testing'])) {
            $this->error('La reconciliación está restringida al entorno local.');

            return self::FAILURE;
        }
        $disk = config('academic.files.disk');
        $storage = Storage::disk($disk);
        $cutoff = now()->subHours(24)->timestamp;
        $removed = 0;
        try {
            foreach ($storage->allFiles('email-imports') as $path) {
                if (! preg_match('#\Aemail-imports/[0-9a-f-]{36}/[0-9a-f-]{36}\.(?:pdf|doc|docx)\z#iD', $path)) {
                    continue;
                }
                if ($storage->lastModified($path) >= $cutoff) {
                    continue;
                }
                if (AcademicProductFile::query()->where('disk', $disk)->where('path', $path)->exists()) {
                    continue;
                }
                $storage->delete($path);
                $removed++;
            }
        } catch (Throwable) {
            $this->error('No se pudo reconciliar el almacenamiento privado local.');

            return self::FAILURE;
        }
        $this->line("Archivos huérfanos eliminados: {$removed}");

        return self::SUCCESS;
    }
}
