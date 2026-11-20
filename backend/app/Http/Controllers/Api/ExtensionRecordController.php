<?php

namespace App\Http\Controllers\Api;

use App\Http\Controllers\Controller;
use App\Models\ExtensionRecord;
use App\Services\ExtensionRecordService;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;

class ExtensionRecordController extends Controller
{
    public function index(Request $request, ExtensionRecordService $records): JsonResponse
    {
        $filters = $request->validate(['per_page' => ['sometimes', 'integer', 'min:1', 'max:50']], $this->messages(), $this->attributes());
        $page = $records->paginate($request->user(), (int) ($filters['per_page'] ?? 12));

        return response()->json([
            'data' => $page->getCollection()->map(fn (ExtensionRecord $record) => $records->present($record))->all(),
            'meta' => [
                'current_page' => $page->currentPage(),
                'last_page' => $page->lastPage(),
                'per_page' => $page->perPage(),
                'total' => $page->total(),
            ],
        ]);
    }

    public function store(Request $request, ExtensionRecordService $records): JsonResponse
    {
        $data = $request->validate($this->rules(), $this->messages(), $this->attributes());
        $record = $records->create($request->user(), $data);

        return response()->json(['data' => $records->present($record)], 201);
    }

    public function update(Request $request, ExtensionRecord $record, ExtensionRecordService $records): JsonResponse
    {
        $data = $request->validate($this->rules(true), $this->messages(), $this->attributes());
        $updated = $records->update($request->user(), $record, $data);

        return response()->json(['data' => $records->present($updated)]);
    }

    private function rules(bool $partial = false): array
    {
        $required = $partial ? ['sometimes', 'required'] : ['required'];

        return [
            'extension_type_id' => [...$required, 'integer', 'exists:extension_types,id'],
            'title' => [...$required, 'string', 'max:255'],
            'organization_name' => ['sometimes', 'nullable', 'string', 'max:255'],
            'participants' => ['sometimes', 'array', 'max:50'],
            'participants.*' => ['required', 'string', 'max:200', 'distinct:ignore_case'],
            'start_date' => ['sometimes', 'nullable', 'date'],
            'end_date' => ['sometimes', 'nullable', 'date', 'after_or_equal:start_date'],
            'summary' => [...$required, 'string', 'max:5000'],
        ];
    }

    private function messages(): array
    {
        return [
            'required' => 'El campo :attribute es obligatorio.',
            'integer' => 'Seleccioná una opción válida para :attribute.',
            'exists' => 'El tipo seleccionado para :attribute no existe.',
            'string' => 'El campo :attribute debe ser texto.',
            'array' => 'El campo :attribute debe contener una lista válida.',
            'max' => 'El campo :attribute no puede superar :max.',
            'date' => 'Ingresá una fecha válida para :attribute.',
            'after_or_equal' => 'La fecha de finalización debe ser igual o posterior a la fecha de inicio.',
            'distinct' => 'El campo :attribute no puede repetir valores.',
        ];
    }

    private function attributes(): array
    {
        return [
            'per_page' => 'resultados por página',
            'extension_type_id' => 'tipo de actividad',
            'title' => 'título',
            'organization_name' => 'organización contraparte',
            'participants' => 'participantes',
            'participants.*' => 'participante',
            'start_date' => 'fecha de inicio',
            'end_date' => 'fecha de finalización',
            'summary' => 'descripción',
        ];
    }
}
