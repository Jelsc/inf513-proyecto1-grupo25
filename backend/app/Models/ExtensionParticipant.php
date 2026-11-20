<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Attributes\Fillable;
use Illuminate\Database\Eloquent\Model;
use Illuminate\Database\Eloquent\Relations\BelongsToMany;

#[Fillable(['name'])]
class ExtensionParticipant extends Model
{
    public function records(): BelongsToMany
    {
        return $this->belongsToMany(ExtensionRecord::class, 'extension_record_participants')
            ->withPivot('position')
            ->orderBy('extension_record_participants.position');
    }
}
