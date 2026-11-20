<?php

namespace App\Http\Controllers\Api;

use App\Http\Controllers\Controller;
use App\Services\NavigationMenuService;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;

class NavigationMenuController extends Controller
{
    public function index(Request $request, NavigationMenuService $menu): JsonResponse
    {
        return response()->json(['data' => $menu->forRole($request->user())]);
    }
}
