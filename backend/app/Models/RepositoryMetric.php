<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Model;

class RepositoryMetric extends Model
{
    protected $primaryKey = 'metric_key';

    public $incrementing = false;

    protected $keyType = 'string';

    protected function casts(): array
    {
        return ['count' => 'integer'];
    }
}
