<?php

namespace App\Services;

use App\Models\AcademicProduct;
use App\Models\AcademicProductFile;
use App\Models\User;
use App\Repositories\AcademicProductFileRepository;
use App\Repositories\AcademicProductRepository;
use Illuminate\Http\UploadedFile;
use Illuminate\Support\Facades\Storage;
use Illuminate\Support\Str;
use Illuminate\Validation\ValidationException;
use Symfony\Component\HttpFoundation\StreamedResponse;
use Symfony\Component\HttpKernel\Exception\HttpException;
use Throwable;

class AcademicProductFileService
{
    public function __construct(
        private readonly AcademicProductFileRepository $files,
        private readonly AcademicProductRepository $products,
    ) {}

    public function list(User $user, AcademicProduct $product): array
    {
        $this->assertCanAccess($user, $product);

        return $this->files->list($product)->map(fn (AcademicProductFile $file) => $this->present($file))->all();
    }

    public function upload(User $user, AcademicProduct $product, UploadedFile $uploadedFile, bool $makePrimary, ?callable $stored = null): array
    {
        $this->assertCanManage($user, $product);
        $diskName = config('academic.files.disk');
        $mimeType = $uploadedFile->getMimeType() ?: 'application/octet-stream';
        $extension = strtolower($uploadedFile->guessExtension() ?: '');
        if (! in_array($extension, config('academic.files.extensions', []), true)) {
            throw ValidationException::withMessages(['file' => ['El archivo debe ser PDF, DOC o DOCX.']]);
        }
        if (strtolower(pathinfo($uploadedFile->getClientOriginalName(), PATHINFO_EXTENSION)) !== $extension) {
            throw ValidationException::withMessages(['file' => ['La extensión del archivo no coincide con su contenido.']]);
        }
        $expectedMime = match ($extension) {
            'pdf' => 'application/pdf', 'doc' => 'application/msword',
            'docx' => 'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
        };
        if ($uploadedFile->getClientMimeType() !== $expectedMime || ($mimeType !== $expectedMime && ! ($extension === 'docx' && $mimeType === 'application/zip'))) {
            throw ValidationException::withMessages(['file' => ['El tipo MIME no coincide con un documento admitido.']]);
        }

        $originalName = $this->safeOriginalName($uploadedFile->getClientOriginalName());
        $filename = Str::uuid().'.'.$extension;
        $path = $stored === null ? 'products/'.$product->id.'/'.$filename : 'email-imports/'.Str::uuid().'/'.$filename;
        $hash = hash_file('sha256', $uploadedFile->getRealPath());
        if ($hash === false) {
            throw new HttpException(422, 'No se pudo verificar el archivo. Volvé a seleccionarlo.');
        }

        try {
            $storedPath = Storage::disk($diskName)->putFileAs(dirname($path), $uploadedFile, $filename);
            if ($storedPath === false) {
                throw new HttpException(500, 'No se pudo guardar el archivo. Intentá nuevamente.');
            }
            if ($stored !== null) {
                $stored($diskName, $storedPath);
            }

            $file = $this->files->create($product, $user, [
                'disk' => $diskName,
                'path' => $storedPath,
                'original_name' => $originalName,
                'mime_type' => $mimeType,
                'extension' => $extension,
                'size_bytes' => $uploadedFile->getSize(),
                'sha256' => $hash,
            ], $makePrimary);

            return $this->present($file);
        } catch (Throwable $exception) {
            try {
                Storage::disk($diskName)->delete($path);
            } catch (Throwable $cleanupException) {
                report($cleanupException);
            }

            if ($exception instanceof HttpException || $exception instanceof ValidationException) {
                throw $exception;
            }

            report($exception);
            throw new HttpException(500, 'No se pudo guardar el archivo. Intentá nuevamente.', $exception);
        }
    }

    public function setPrimary(User $user, AcademicProduct $product, int $fileId): array
    {
        $this->assertCanManage($user, $product);
        $file = $this->files->findActive($product, $fileId);
        abort_if($file === null, 404, 'El archivo solicitado no está disponible.');

        return $this->present($this->files->setPrimary($product, $file));
    }

    public function archive(User $user, AcademicProduct $product, int $fileId): array
    {
        $this->assertCanManage($user, $product);
        $file = $this->files->findActive($product, $fileId);
        abort_if($file === null, 404, 'El archivo solicitado no está disponible.');

        return $this->present($this->files->archive($file, $user));
    }

    public function privateDownload(User $user, AcademicProduct $product, int $fileId): StreamedResponse
    {
        $this->assertCanAccess($user, $product);
        $file = $this->files->findActive($product, $fileId);
        abort_if($file === null, 404, 'El archivo solicitado no está disponible.');

        return $this->download($file, 'private, no-store');
    }

    public function publicDownload(string $code): StreamedResponse
    {
        $product = $this->products->findPublishedByCode($code);
        abort_if($product === null, 404, 'El producto solicitado no está publicado.');
        $file = $this->products->activePrimaryFile($product);
        abort_if($file === null, 404, 'El documento público del producto no está disponible.');

        return $this->download($file, 'no-store');
    }

    private function assertCanAccess(User $user, AcademicProduct $product): void
    {
        abort_unless($user->isAdministrator() || $product->owner_id === $user->id, 403, 'No tenés permiso para acceder a los archivos de este producto.');
    }

    private function assertCanManage(User $user, AcademicProduct $product): void
    {
        $this->assertCanAccess($user, $product);
        abort_unless(in_array($product->status, ['draft', 'observed'], true), 409, 'Los archivos no se pueden modificar en el estado actual del producto.');
    }

    private function download(AcademicProductFile $file, string $cacheControl): StreamedResponse
    {
        return Storage::disk($file->disk)->download($file->path, $this->downloadName($file), [
            'Content-Type' => $file->mime_type,
            'X-Content-Type-Options' => 'nosniff',
            'Cache-Control' => $cacheControl,
        ]);
    }

    private function present(AcademicProductFile $file): array
    {
        return [
            'id' => $file->id,
            'original_name' => $file->original_name,
            'mime_type' => $file->mime_type,
            'extension' => $file->extension,
            'size_bytes' => $file->size_bytes,
            'version' => $file->version,
            'is_primary' => $file->is_primary,
            'is_active' => $file->is_active,
            'uploaded_by' => $file->uploadedBy?->only(['id', 'name']),
            'archived_by' => $file->archivedBy?->only(['id', 'name']),
            'archived_at' => $file->archived_at,
            'created_at' => $file->created_at,
        ];
    }

    private function safeOriginalName(string $name): string
    {
        $basename = basename(str_replace('\\', '/', $name));
        $safeName = preg_replace('/[\x00-\x1F\x7F]/u', '', $basename) ?: 'documento';

        return mb_substr(trim($safeName), 0, 255) ?: 'documento';
    }

    private function downloadName(AcademicProductFile $file): string
    {
        $name = Str::ascii($file->original_name);

        return $name !== '' ? $name : 'documento.'.$file->extension;
    }
}
