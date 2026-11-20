<?php

namespace App\Http\Controllers\Api;

use App\Http\Controllers\Controller;
use App\Services\RepositoryMetricsService;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;
use Illuminate\Support\Facades\Auth;
use Illuminate\Support\Facades\Log;
use Illuminate\Validation\ValidationException;

class AuthController extends Controller
{
    public function login(Request $request, RepositoryMetricsService $metrics): JsonResponse
    {
        $credentials = $request->validate([
            'email' => ['required', 'email'],
            'password' => ['required', 'string'],
        ], [
            'email.required' => 'Ingresá tu correo electrónico.',
            'email.email' => 'Ingresá un correo electrónico válido.',
            'password.required' => 'Ingresá tu contraseña.',
        ]);

        if (! Auth::attempt($credentials)) {
            Log::warning('Intento de inicio de sesión rechazado');
            $metrics->recordLoginAttempt(false, null, $request->ip(), 'wrong_credentials');
            throw ValidationException::withMessages(['email' => 'El correo o la contraseña no son correctos.']);
        }

        $request->session()->regenerate();
        $user = $request->user();

        if (! $user->is_active) {
            Auth::logout();
            $request->session()->invalidate();
            $request->session()->regenerateToken();
            Log::notice('Inicio de sesión rechazado para cuenta inactiva');
            $metrics->recordLoginAttempt(false, null, $request->ip(), 'inactive_account');
            throw ValidationException::withMessages(['email' => 'La cuenta está deshabilitada. Contactá al administrador.']);
        }

        Log::info('Inicio de sesión aceptado');
        $metrics->recordLoginAttempt(true, $user, $request->ip());

        return response()->json(['data' => $this->identity($user)]);
    }

    public function logout(Request $request): JsonResponse
    {
        Auth::guard('web')->logout();
        $request->session()->invalidate();
        $request->session()->regenerateToken();

        return response()->json(['message' => 'Sesión cerrada.']);
    }

    public function current(Request $request): JsonResponse
    {
        return response()->json(['data' => $this->identity($request->user())]);
    }

    private function identity($user): array
    {
        return ['id' => $user->id, 'name' => $user->name, 'email' => $user->email, 'role' => $user->role];
    }
}
