<?php

namespace App\Http\Controllers\Api;

use App\Http\Controllers\Controller;
use App\Models\News;
use App\Services\NewsService;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;

class NewsManagementController extends Controller
{
    public function index(NewsService $news): JsonResponse
    {
        return response()->json(['data' => $news->listForAdministration()]);
    }

    public function store(Request $request, NewsService $news): JsonResponse
    {
        $data = $request->validate([
            'title' => ['required', 'string', 'max:180'],
            'summary' => ['required', 'string', 'max:300'],
            'body' => ['required', 'string', 'max:50000'],
        ], $this->messages(), $this->attributes());

        return response()->json(['data' => $news->create($data)], 201);
    }

    public function update(Request $request, News $newsItem, NewsService $news): JsonResponse
    {
        $data = $request->validate([
            'title' => ['sometimes', 'required', 'string', 'max:180'],
            'summary' => ['sometimes', 'required', 'string', 'max:300'],
            'body' => ['sometimes', 'required', 'string', 'max:50000'],
        ], $this->messages(), $this->attributes());

        return response()->json(['data' => $news->update($newsItem, $data)]);
    }

    public function publish(News $newsItem, NewsService $news): JsonResponse
    {
        return response()->json(['data' => $news->publish($newsItem)]);
    }

    private function messages(): array
    {
        return [
            'required' => 'El campo :attribute es obligatorio.',
            'string' => 'El campo :attribute debe ser texto.',
            'max' => 'El campo :attribute no puede superar :max caracteres.',
        ];
    }

    private function attributes(): array
    {
        return ['title' => 'título', 'summary' => 'resumen', 'body' => 'contenido'];
    }
}
