<?php

namespace App\Http\Controllers\Api;

use App\Http\Controllers\Controller;
use App\Services\ExtensionRecordService;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;
use Illuminate\Validation\Rule;

class ExtensionTypeController extends Controller
{
    public function index(Request $request, ExtensionRecordService $records): JsonResponse
    {
        return response()->json(['data' => $records->typesForSelection()]);
    }

    public function administrationIndex(ExtensionRecordService $records): JsonResponse
    {
        return response()->json(['data' => $records->typesForAdministration()]);
    }

    public function store(Request $request, ExtensionRecordService $records): JsonResponse
    {
        $data = $request->validate([
            'name' => ['required', 'string', 'max:160', Rule::unique('extension_types', 'name')],
        ], $this->messages(), $this->attributes());

        return response()->json(['data' => $records->createType($data)], 201);
    }

    public function update(Request $request, int $extensionType, ExtensionRecordService $records): JsonResponse
    {
        $data = $request->validate([
            'name' => ['sometimes', 'required', 'string', 'max:160', Rule::unique('extension_types', 'name')->ignore($extensionType)],
            'is_active' => ['sometimes', 'boolean'],
        ], $this->messages(), $this->attributes());

        $type = $records->updateType($extensionType, $data);

        return response()->json(['data' => $type]);
    }

    private function messages(): array
    {
        return [
            'required' => 'El campo :attribute es obligatorio.',
            'string' => 'El campo :attribute debe ser texto.',
            'max' => 'El campo :attribute no puede superar :max caracteres.',
            'unique' => 'Ya existe un tipo con ese nombre.',
            'boolean' => 'El estado seleccionado no es válido.',
        ];
    }

    private function attributes(): array
    {
        return ['name' => 'nombre', 'is_active' => 'estado'];
    }
}
