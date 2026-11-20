<?php

namespace App\Services;

use App\Models\User;
use Illuminate\Support\Collection;
use Illuminate\Support\Facades\Hash;

class UserAccountService
{
    public function list(): Collection
    {
        return User::query()->orderBy('name')->get(['id', 'name', 'email', 'role', 'is_active', 'created_at']);
    }

    public function create(array $attributes): User
    {
        $attributes['password'] = Hash::make($attributes['password']);

        return User::create($attributes);
    }

    public function update(User $user, array $attributes): User
    {
        if (isset($attributes['password'])) {
            $attributes['password'] = Hash::make($attributes['password']);
        }

        $user->update($attributes);

        return $user->refresh();
    }
}
