<?php

return [
    'files' => [
        'disk' => env('ACADEMIC_FILES_DISK', 'academic_private'),
        'max_kilobytes' => (int) env('ACADEMIC_FILE_MAX_KILOBYTES', 20480),
        'extensions' => ['pdf', 'doc', 'docx'],
    ],
];
