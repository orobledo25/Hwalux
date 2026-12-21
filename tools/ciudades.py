#!/usr/bin/env python3
"""Genera app/src/main/assets/ciudades.txt: ciudades de más de 5000 habitantes (1000 donde se habla español),
de mayor a menor, con sus nombres en español y en inglés. Datos: GeoNames (https://www.geonames.org), licencia CC BY 4.0, válida para uso comercial.

Uso: python -I tools/ciudades.py <carpeta con cities1000.zip, admin1CodesASCII.txt y alternateNamesV2.zip>
     (de https://download.geonames.org/export/dump/)

Formato: regiones («código<TAB>nombre en español<TAB>nombre en inglés, si es otro»), una línea vacía y ciudades
(«nombre<TAB>otro nombre o vacío<TAB>código de región o de país<TAB>latitud<TAB>longitud<TAB>tamaño»).
El tamaño es la raíz de los habitantes (entre 300 y 400 000): con él se sabe en qué ciudad se está.
"""
import io, math, os, re, sys, unicodedata, zipfile

src = sys.argv[1]
out = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'app', 'src', 'main', 'assets', 'ciudades.txt')

HISPANIC = set('MX AR CO PE CL EC VE BO PY UY GT HN SV NI CR PA CU DO PR'.split())

cities = []
with zipfile.ZipFile(os.path.join(src, 'cities1000.zip')) as z, io.TextIOWrapper(z.open('cities1000.txt'), 'utf-8') as f:
    for line in f:
        c = line.rstrip('\n').split('\t')
        if c[7] in ('PPLX', 'PPLH', 'PPLQ', 'PPLW'):  # barrios y lugares abandonados
            continue
        if int(c[14] or 0) < (1000 if c[8] in HISPANIC or c[8] == 'ES' else 5000) and c[7] not in ('PPLC', 'PPLA'):
            continue
        cities.append((int(c[14] or 0), c[0], c[1], c[4], c[5], c[8], c[10]))
cities.sort(key=lambda c: -c[0])

admin = {}
with open(os.path.join(src, 'admin1CodesASCII.txt'), encoding='utf-8') as f:
    for line in f:
        code, name, _, gid = line.rstrip('\n').split('\t')
        admin[code] = (name, gid)

wanted = {c[1] for c in cities} | {g for _, g in admin.values()}
spanish = {}
with zipfile.ZipFile(os.path.join(src, 'alternateNamesV2.zip')) as z, io.TextIOWrapper(z.open('alternateNamesV2.txt'), 'utf-8') as f:
    for line in f:
        c = line.rstrip('\n').split('\t')
        if c[2] != 'es' or c[1] not in wanted or c[6] == '1' or c[7] == '1':  # coloquial o histórico
            continue
        score = (2 if c[4] == '1' else 0) - (1 if c[5] == '1' else 0)
        if c[1] not in spanish or score > spanish[c[1]][0]:
            spanish[c[1]] = (score, c[3].strip())

SHORT = {'Coahuila de Zaragoza': 'Coahuila', 'Michoacán de Ocampo': 'Michoacán', 'Querétaro de Arteaga': 'Querétaro', 'Veracruz-Llave': 'Veracruz'}

# Las que se conocen por otro nombre que el de GeoNames.
USUAL = {'Ciudad Delicias': 'Delicias'}


def plain(s):
    return ''.join(c for c in unicodedata.normalize('NFD', s) if not unicodedata.combining(c)).lower()


def city_name(gid, name, cc):
    es = spanish.get(gid, (0, name))[1]
    # Donde se habla español el nombre principal ya es el de uso; el otro suele ser el oficial largo.
    if cc in HISPANIC and ' City' not in name and plain(es) != plain(name):
        return name
    return es


def region_name(code):
    n, g = admin[code]
    n = spanish.get(g, (0, n))[1]
    if n != 'Estado de México':
        n = re.sub(r'^(Estado|Provincia|Departamento|Región|Comunidad Autónoma|Comunidad Foral|Ciudad Autónoma(?! de Buenos)) (de la |de las |de los |del |de )(?=[A-ZÁÉÍÓÚ]|Islas)', '', n)
    return SHORT.get(n, n[:1].upper() + n[1:])


rows, used, seen = [], {}, set()
for pop, gid, name, lat, lon, cc, a1 in cities:
    code = f'{cc}.{a1}'
    es = city_name(gid, name, cc)
    es = USUAL.get(es, es)
    if code in admin:
        used[code] = region_name(code)
    else:
        code = cc
    if (es, code) in seen:
        continue
    seen.add((es, code))
    rows.append(f"{es}\t{'' if es == name else name}\t{code}\t{float(lat):.2f}\t{float(lon):.2f}\t{round(math.sqrt(min(max(pop, 300), 400000)))}")

os.makedirs(os.path.dirname(out), exist_ok=True)
with open(out, 'w', encoding='utf-8', newline='\n') as f:
    f.write('\n'.join(f'{k}\t{v}' + (f'\t{admin[k][0]}' if admin[k][0] != v else '') for k, v in sorted(used.items())) + '\n\n' + '\n'.join(rows) + '\n')
print(len(rows), 'ciudades,', len(used), 'regiones,', os.path.getsize(out), 'bytes')
