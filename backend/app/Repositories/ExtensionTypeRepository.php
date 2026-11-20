<?php

namespace App\Repositories;

use App\Models\ExtensionType;
use Illuminate\Database\Eloquent\Collection;

class ExtensionTypeRepository
{
    public function list(bool $includeInactive): Collection
    {
        return ExtensionType::query()
            ->when(! $includeInactive, fn ($query) => $query->where('is_active', true))
            ->orderBy('name')
            ->get();
    }

    public function isActive(int $id): bool
    {
        return ExtensionType::query()->whereKey($id)->where('is_active', true)->exists();
    }

    public function create(array $attributes): ExtensionType
    {
        return ExtensionType::query()->create($attributes)->refresh();
    }

    public function update(int $id, array $attributes): ExtensionType
    {
        $type = ExtensionType::query()->findOrFail($id);
        $type->update($attributes);

        return $type->refresh();
    }
}
