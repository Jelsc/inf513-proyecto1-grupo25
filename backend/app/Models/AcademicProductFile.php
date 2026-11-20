<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Attributes\Fillable;
use Illuminate\Database\Eloquent\Attributes\Hidden;
use Illuminate\Database\Eloquent\Model;
use Illuminate\Database\Eloquent\Relations\BelongsTo;

#[Fillable(['academic_product_id', 'uploaded_by_id', 'archived_by_id', 'disk', 'path', 'original_name', 'mime_type', 'extension', 'size_bytes', 'sha256', 'version', 'is_primary', 'is_active', 'archived_at'])]
#[Hidden(['disk', 'path', 'sha256'])]
class AcademicProductFile extends Model
{
    protected function casts(): array
    {
        return [
            'size_bytes' => 'integer',
            'version' => 'integer',
            'is_primary' => 'boolean',
            'is_active' => 'boolean',
            'archived_at' => 'datetime',
        ];
    }

    public function product(): BelongsTo
    {
        return $this->belongsTo(AcademicProduct::class, 'academic_product_id');
    }

    public function uploadedBy(): BelongsTo
    {
        return $this->belongsTo(User::class, 'uploaded_by_id');
    }

    public function archivedBy(): BelongsTo
    {
        return $this->belongsTo(User::class, 'archived_by_id');
    }
}
