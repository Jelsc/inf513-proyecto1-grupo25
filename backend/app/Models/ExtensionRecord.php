<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Attributes\Fillable;
use Illuminate\Database\Eloquent\Model;
use Illuminate\Database\Eloquent\Relations\BelongsTo;
use Illuminate\Database\Eloquent\Relations\BelongsToMany;

#[Fillable(['owner_id', 'extension_type_id', 'title', 'organization_name', 'start_date', 'end_date', 'summary', 'status'])]
class ExtensionRecord extends Model
{
    protected function casts(): array
    {
        return ['start_date' => 'date:Y-m-d', 'end_date' => 'date:Y-m-d'];
    }

    public function owner(): BelongsTo
    {
        return $this->belongsTo(User::class, 'owner_id');
    }

    public function type(): BelongsTo
    {
        return $this->belongsTo(ExtensionType::class, 'extension_type_id');
    }

    public function participants(): BelongsToMany
    {
        return $this->belongsToMany(ExtensionParticipant::class, 'extension_record_participants')
            ->withPivot('position')
            ->orderBy('extension_record_participants.position');
    }
}
