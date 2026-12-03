-- NEW disposable database only. Existing schema stops setup.
CREATE DATABASE main_year;
USE main_year;
CREATE TABLE trips (id INT PRIMARY KEY, route_code VARCHAR(10), trip_day DATE,
  payload CHAR(80) NOT NULL, KEY ix_trip_day (trip_day)) ENGINE=InnoDB;
CREATE TEMPORARY TABLE d(i INT);
INSERT INTO d VALUES (0),(1),(2),(3),(4),(5),(6),(7),(8),(9);
CREATE TABLE digits AS SELECT * FROM d;
INSERT INTO trips
SELECT n, CONCAT('R',n%73), DATE_ADD('1970-01-01',INTERVAL (n%20000) DAY), REPEAT('x',80)
FROM (SELECT a.i+10*b.i+100*c.i+1000*e.i+10000*f.i+100000*g.i AS n
FROM digits a CROSS JOIN digits b CROSS JOIN digits c CROSS JOIN digits e CROSS JOIN digits f CROSS JOIN digits g WHERE g.i<3) AS numbers;
DROP TABLE digits;
INSERT INTO trips VALUES (300000,NULL,'2021-01-01','boundary'),(300001,'R0','2021-12-31','boundary'),
(300002,'R0','2022-01-01','boundary'),(300003,'R0',NULL,'null date');
ANALYZE TABLE trips;
