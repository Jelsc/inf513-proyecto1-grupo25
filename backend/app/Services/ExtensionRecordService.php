<?php

namespace App\Services;

use App\Models\ExtensionRecord;
use App\Models\ExtensionType;
use App\Models\User;
use App\Repositories\ExtensionRecordRepository;
use App\Repositories\ExtensionTypeRepository;
use Illuminate\Contracts\Pagination\LengthAwarePaginator;
use Illuminate\Database\Eloquent\Collection;
use Illuminate\Validation\ValidationException;

class ExtensionRecordService
{
    public function __construct(
        private readonly ExtensionRecordRepository $records,
        private readonly ExtensionTypeRepository $types,
    ) {}

    public function paginate(User $user, int $perPage): LengthAwarePaginator
    {
        return $this->records->paginate($user, $user->isAdministrator(), min(max($perPage, 1), 50));
    }

    public function typesForSelection(): Collection
    {
        return $this->types->list(true);
    }

    public function typesForAdministration(): Collection
    {
        return $this->types->list(true);
    }

    public function create(User $owner, array $attributes): ExtensionRecord
    {
        $participants = $attributes['participants'] ?? [];
        unset($attributes['participants']);
        $this->assertValidPeriod($attributes);
        $this->assertActiveType((int) $attributes['extension_type_id']);

        return $this->records->create($attributes, $owner, $participants);
    }

    public function update(User $user, ExtensionRecord $record, array $attributes): ExtensionRecord
    {
        abort_unless($user->isAdministrator() || $record->owner_id === $user->id, 403, 'Solo quien registró esta actividad o una persona administradora puede modificarla.');

        $participants = array_key_exists('participants', $attributes) ? ($attributes['participants'] ?? []) : null;
        unset($attributes['participants'], $attributes['owner_id'], $attributes['status']);
        $this->assertValidPeriod(array_merge([
            'start_date' => $attributes['start_date'] ?? $record->start_date?->toDateString(),
            'end_date' => $attributes['end_date'] ?? $record->end_date?->toDateString(),
        ], $attributes));

        if (isset($attributes['extension_type_id']) && (int) $attributes['extension_type_id'] !== (int) $record->extension_type_id) {
            $this->assertActiveType((int) $attributes['extension_type_id']);
        }

        return $this->records->update($record, $attributes, $participants);
    }

    public function present(ExtensionRecord $record): array
    {
        return $this->records->present($record);
    }

    public function createType(array $attributes): ExtensionType
    {
        return $this->types->create($attributes);
    }

    public function updateType(int $id, array $attributes): ExtensionType
    {
        return $this->types->update($id, $attributes);
    }

    private function assertActiveType(int $typeId): void
    {
        abort_unless($this->types->isActive($typeId), 422, 'Seleccioná un tipo de extensión activo.');
    }

    private function assertValidPeriod(array $attributes): void
    {
        if (! empty($attributes['start_date']) && ! empty($attributes['end_date']) && $attributes['end_date'] < $attributes['start_date']) {
            throw ValidationException::withMessages([
                'end_date' => ['La fecha de finalización debe ser igual o posterior a la fecha de inicio.'],
            ]);
        }
    }
}
