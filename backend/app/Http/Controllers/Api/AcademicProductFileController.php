<?php

namespace App\Http\Controllers\Api;

use App\Http\Controllers\Controller;
use App\Models\AcademicProduct;
use App\Services\AcademicProductFileService;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;
use Illuminate\Validation\Rules\File;
use Symfony\Component\HttpFoundation\StreamedResponse;

class AcademicProductFileController extends Controller
{
    public function index(Request $request, AcademicProduct $product, AcademicProductFileService $files): JsonResponse
    {
        return response()->json(['data' => $files->list($request->user(), $product)]);
    }

    public function store(Request $request, AcademicProduct $product, AcademicProductFileService $files): JsonResponse
    {
        $maxKilobytes = (int) config('academic.files.max_kilobytes', 20480);
        $data = $request->validate([
            'file' => ['required', File::types(config('academic.files.extensions', ['pdf', 'doc', 'docx']))->max($maxKilobytes.'kb')],
            'is_primary' => ['sometimes', 'boolean'],
        ], [
            'required' => 'Seleccioná un documento para adjuntar.',
            'file.uploaded' => 'No se pudo recibir el documento. Intentá nuevamente.',
            'file.mimes' => 'El documento debe ser PDF, DOC o DOCX.',
            'file.max' => 'El documento no puede superar :max kilobytes.',
            'boolean' => 'La selección del documento principal no es válida.',
        ], ['file' => 'archivo', 'is_primary' => 'documento principal']);

        return response()->json([
            'data' => $files->upload($request->user(), $product, $data['file'], (bool) ($data['is_primary'] ?? false)),
        ], 201);
    }

    public function makePrimary(Request $request, AcademicProduct $product, int $fileId, AcademicProductFileService $files): JsonResponse
    {
        return response()->json(['data' => $files->setPrimary($request->user(), $product, $fileId)]);
    }

    public function archive(Request $request, AcademicProduct $product, int $fileId, AcademicProductFileService $files): JsonResponse
    {
        return response()->json(['data' => $files->archive($request->user(), $product, $fileId)]);
    }

    public function download(Request $request, AcademicProduct $product, int $fileId, AcademicProductFileService $files): StreamedResponse
    {
        return $files->privateDownload($request->user(), $product, $fileId);
    }
}
