"""Generic profile and archive checks retained without campaign tooling."""
from collections import Counter
import hashlib
import stat
from pathlib import Path, PurePosixPath
from zipfile import ZipFile
from m2m_python_parser import common as c


def profile(bundle):
    roles = {f['id']:f['role'] for f in bundle['source_files']}
    framework = [r for r in bundle['relations'] if r['question']=='MODEL_RELATION_TARGET']
    return {'coverage':bundle['coverage'][0], 'entities':len(bundle['entities']),
        'recognition_subrole_status':[{'recognition':k[0],'subrole':k[1],'status':k[2],'count':v}
            for k,v in sorted(Counter((r['framework']['recognition'],r['subrole'],r['status']) for r in framework).items())],
        'candidate_owner_status':dict(Counter(r['provenance']['owner_status'] for r in bundle['framework_candidates'])),
        'candidate_classification':dict(Counter(r['classification'] for r in bundle['framework_candidates'])),
        'partial_recognition_causes':dict(Counter(tag for r in framework if r['framework']['recognition']=='PARTIAL_RELATIONSHIP'
                                                for tag in r['cause'].split(';') if tag)),
        'roles':dict(Counter(roles.values())),
        'question_status_role':[{'question':k[0],'status':k[1],'role':k[2],'count':v}
            for k,v in sorted(Counter((r['question'],r['status'],roles[r['site']['file_id']]) for r in bundle['relations']).items())],
        'purposes':dict(Counter(r['type_purpose'] for r in bundle['relations'])),
        'limitations':dict(Counter(x.rsplit(':',1)[-1] for x in bundle['analysis']['limitations']))}


def verify_archive(archive, expected):
    """One full member stream verifies CRC (ZipExtFile), length and SHA."""
    with ZipFile(archive) as z:
        infos = z.infolist()
        c.check(len(infos) == len(expected) and {i.filename for i in infos} == set(expected), 'archive membership')
        for info in infos:
            name = info.filename
            c.check(not info.is_dir() and not PurePosixPath(name).is_absolute() and
                    '\\' not in name and ':' not in name and all(p not in {'', '.', '..'} for p in name.split('/')) and
                    not stat.S_ISLNK(info.external_attr >> 16), 'unsafe archive member')
            h = hashlib.sha256(); size = 0
            with z.open(info) as stream:
                while chunk := stream.read(1024 * 1024):
                    size += len(chunk); h.update(chunk)
            c.check({'sha256': h.hexdigest(), 'byte_length': size} == expected[name], 'archive member digest/length')
    h = hashlib.sha256(); size = 0
    with Path(archive).open('rb') as stream:
        while chunk := stream.read(1024 * 1024):
            size += len(chunk); h.update(chunk)
    return {'path': str(Path(archive).resolve()), 'sha256': h.hexdigest(), 'byte_length': size,
            'member_count': len(expected), 'verification': 'ONE_FULL_CRC_LENGTH_SHA_STREAM_PER_MEMBER'}
