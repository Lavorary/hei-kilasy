package hei.school.submission;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SubmissionController {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JavaMailSender mailSender;

    private Clock clock = Clock.systemDefaultZone();

    @PostMapping("/exercises/{id}/submissions")
    public ResponseEntity<?> submitExercise(@PathVariable long id, @RequestBody Map<String, Object> body) {
        if (body.get("studentId") == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "studentId est obligatoire"));
        }
        long studentId = ((Number) body.get("studentId")).longValue();
        String content = (String) body.get("content");
        String repoUrl = (String) body.get("repoUrl");
        if ((content == null || content.isBlank()) && (repoUrl == null || repoUrl.isBlank())) {
            return ResponseEntity.badRequest().body(Map.of("error", "Il faut du code ou un lien vers un dépôt GitHub"));
        }
        if (repoUrl != null && !repoUrl.isBlank() && !repoUrl.startsWith("https://github.com/")) {
            return ResponseEntity.badRequest().body(Map.of("error", "Le lien doit pointer vers GitHub"));
        }

        List<Map<String, Object>> exercises = jdbcTemplate.queryForList("SELECT * FROM exercise WHERE id = ?", id);
        if (exercises.isEmpty()) {
            return ResponseEntity.status(404).body(Map.of("error", "Exercice introuvable"));
        }
        List<Map<String, Object>> students = jdbcTemplate.queryForList("SELECT * FROM student WHERE id = ?", studentId);
        if (students.isEmpty()) {
            return ResponseEntity.status(404).body(Map.of("error", "Étudiant introuvable"));
        }
        Integer already = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM submission WHERE exercise_id = ? AND student_id = ?", Integer.class, id, studentId);
        if (already != null && already > 0) {
            return ResponseEntity.status(409).body(Map.of("error", "Cet étudiant a déjà soumis cet exercice"));
        }

        LocalDate deadline = exercises.get(0).get("deadline") == null ? null
                : ((java.sql.Date) exercises.get(0).get("deadline")).toLocalDate();
        Integer duration = (Integer) exercises.get(0).get("duration_minutes");
        LocalDateTime now = LocalDateTime.now(clock);
        if (duration != null) {
            List<Map<String, Object>> starts = jdbcTemplate.queryForList(
                    "SELECT started_at FROM exercise_start WHERE exercise_id = ? AND student_id = ?", id, studentId);
            if (starts.isEmpty()) {
                return ResponseEntity.status(422).body(Map.of("error",
                        "Cet exercice est minuté : démarrez-le avec POST /exercises/" + id + "/start avant de soumettre"));
            }
            LocalDateTime startedAt = ((Timestamp) starts.get(0).get("started_at")).toLocalDateTime();
            if (now.isAfter(startedAt.plusMinutes(duration))) {
                return ResponseEntity.status(422).body(Map.of("error",
                        "Temps écoulé : l'exercice durait " + duration + " minutes et a été démarré à " + startedAt));
            }
        }
        boolean late = deadline != null && now.toLocalDate().isAfter(deadline);

        jdbcTemplate.update(
                "INSERT INTO submission (exercise_id, student_id, content, repo_url, submitted_at) VALUES (?, ?, ?, ?, ?)",
                id, studentId, content, repoUrl, Timestamp.valueOf(now));
        Long submissionId = jdbcTemplate.queryForObject("SELECT max(id) FROM submission", Long.class);

        Map<String, Object> result = new HashMap<>();
        result.put("id", submissionId);
        result.put("submittedAt", now);
        result.put("late", late);
        result.put("message", late ? "Soumission enregistrée, mais en retard" : "Soumission enregistrée");
        return ResponseEntity.status(201).body(result);
    }

    @GetMapping("/submissions/{id}")
    public ResponseEntity<?> getSubmissionById(@PathVariable long id) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT s.*, e.title, e.deadline, e.max_points FROM submission s JOIN exercise e ON e.id = s.exercise_id WHERE s.id = ?",
                id);
        if (rows.isEmpty()) {
            return ResponseEntity.status(404).body(Map.of("error", "Soumission introuvable"));
        }
        Map<String, Object> row = rows.get(0);
        LocalDate deadline = toLocalDate(row.get("deadline"));
        LocalDateTime submittedAt = toLocalDateTime(row.get("submitted_at"));

        Map<String, Object> result = new HashMap<>();
        result.put("id", row.get("id"));
        result.put("exercise", row.get("title"));
        result.put("studentId", row.get("student_id"));
        result.put("content", row.get("content"));
        result.put("repoUrl", row.get("repo_url"));
        result.put("submittedAt", submittedAt);
        result.put("late", isLateSubmission(deadline, submittedAt));
        if (row.get("raw_points") != null) {
            double rawPoints = ((BigDecimal) row.get("raw_points")).doubleValue();
            double maxPoints = ((BigDecimal) row.get("max_points")).doubleValue();
            result.put("rawPoints", rawPoints);
            result.put("grade", computeGrade(rawPoints, maxPoints, deadline, submittedAt));
            result.put("feedback", row.get("feedback"));
        }
        return ResponseEntity.ok(result);
    }

    @PutMapping("/submissions/{id}/grade")
    public ResponseEntity<?> gradeSubmission(@PathVariable long id, @RequestBody Map<String, Object> body) {
        if (body.get("points") == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "points est obligatoire"));
        }
        double points = ((Number) body.get("points")).doubleValue();
        String feedback = (String) body.get("feedback");

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT s.*, e.title, e.deadline, e.max_points, st.full_name, st.email, st.phone "
                        + "FROM submission s JOIN exercise e ON e.id = s.exercise_id JOIN student st ON st.id = s.student_id "
                        + "WHERE s.id = ?",
                id);
        if (rows.isEmpty()) {
            return ResponseEntity.status(404).body(Map.of("error", "Soumission introuvable"));
        }
        Map<String, Object> row = rows.get(0);
        double maxPoints = ((BigDecimal) row.get("max_points")).doubleValue();
        if (points < 0 || points > maxPoints) {
            return ResponseEntity.badRequest().body(Map.of("error", "Les points doivent être entre 0 et " + maxPoints));
        }

        persistGrade(id, points, feedback);

        LocalDate deadline = toLocalDate(row.get("deadline"));
        LocalDateTime submittedAt = toLocalDateTime(row.get("submitted_at"));
        boolean late = isLateSubmission(deadline, submittedAt);
        double grade = computeGrade(points, maxPoints, deadline, submittedAt);

        sendGradeEmail((String) row.get("full_name"), (String) row.get("email"), (String) row.get("title"), grade, feedback);
        logSmsNotification((String) row.get("phone"), (String) row.get("title"), grade);

        Map<String, Object> result = new HashMap<>();
        result.put("id", id);
        result.put("rawPoints", points);
        result.put("maxPoints", maxPoints);
        result.put("grade", grade);
        result.put("late", late);
        result.put("feedback", feedback);
        return ResponseEntity.ok(result);
    }

    private LocalDate toLocalDate(Object value) {
        return value == null ? null : ((java.sql.Date) value).toLocalDate();
    }

    private LocalDateTime toLocalDateTime(Object value) {
        return ((Timestamp) value).toLocalDateTime();
    }

    private boolean isLateSubmission(LocalDate deadline, LocalDateTime submittedAt) {
        return deadline != null && submittedAt.toLocalDate().isAfter(deadline);
    }

    private double computeGrade(double rawPoints, double maxPoints, LocalDate deadline, LocalDateTime submittedAt) {
        long minutesLate = deadline == null ? 0
                : java.time.Duration.between(deadline.plusDays(1).atStartOfDay(), submittedAt).toMinutes();
        long daysLate = minutesLate <= 0 ? 0 : (minutesLate + 1439) / 1440;
        double penalty = Math.min(daysLate * 0.10, 0.50);
        return Math.round(rawPoints / maxPoints * 20 * (1 - penalty) * 10) / 10.0;
    }

    private void persistGrade(long submissionId, double points, String feedback) {
        jdbcTemplate.update("UPDATE submission SET raw_points = ?, feedback = ?, graded_at = now() WHERE id = ?",
                points, feedback, submissionId);
    }

    private void sendGradeEmail(String fullName, String email, String exerciseTitle, double grade, String feedback) {
        String firstName = fullName.split(" ")[0];
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom("notes@kilasy.test");
        message.setTo(email);
        message.setSubject("Kilasy : nouvelle note pour " + exerciseTitle);
        String text = "Bonjour " + firstName + ",\n\n"
                + "Ta note pour « " + exerciseTitle + " » est disponible : " + grade + "/20.\n";
        if (feedback != null && !feedback.isBlank()) {
            text += "\nCommentaire de l'enseignant : " + feedback + "\n";
        }
        text += "\nL'équipe Kilasy";
        message.setText(text);
        mailSender.send(message);
        System.out.println("Email de note envoyé à " + email);
    }

    private void logSmsNotification(String phone, String exerciseTitle, double grade) {
        System.out.println("[SMS] " + phone + " : Votre note pour « " + exerciseTitle
                + " » est disponible : " + String.valueOf(grade).replace('.', ',') + "/20.");
    }
}
