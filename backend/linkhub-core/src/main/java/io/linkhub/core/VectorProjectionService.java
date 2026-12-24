package io.linkhub.core;

import io.linkhub.common.model.VectorProjectionResult;
import io.linkhub.common.model.VectorSearchHit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Pure Java 21 Principal Component Analysis (PCA via Power Iteration + Hotelling deflation)
 * projecting high-dimensional query & neighbor embeddings (e.g. 768d / 1536d) into 2D coordinates.
 * Automatically falls back to radial similarity layout if hits do not include raw vectors.
 */
@Service
public class VectorProjectionService {

    public VectorProjectionResult projectTo2D(List<Double> queryVector, List<VectorSearchHit> hits) {
        boolean allHaveVectors = queryVector != null && !queryVector.isEmpty()
                && !hits.isEmpty()
                && hits.stream().allMatch(h -> h.vector() != null && h.vector().size() == queryVector.size());

        if (!allHaveVectors) {
            return radialSimilarityProjection(queryVector != null ? queryVector.size() : 0, hits);
        }

        int n = hits.size() + 1; // index 0 = query vector
        int d = queryVector.size();
        double[][] matrix = new double[n][d];
        for (int j = 0; j < d; j++) matrix[0][j] = queryVector.get(j);
        for (int i = 0; i < hits.size(); i++) {
            List<Double> v = hits.get(i).vector();
            for (int j = 0; j < d; j++) matrix[i + 1][j] = v.get(j);
        }

        // Mean-center data
        double[] mean = new double[d];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < d; j++) mean[j] += matrix[i][j];
        }
        for (int j = 0; j < d; j++) mean[j] /= n;

        double[][] centered = new double[n][d];
        double totalVar = 0.0;
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < d; j++) {
                double c = matrix[i][j] - mean[j];
                centered[i][j] = c;
                totalVar += c * c;
            }
        }

        // Compute top-2 principal axes using Gram matrix (N x N is tiny: N <= 201 even when D = 4096!)
        double[][] gram = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int k = i; k < n; k++) {
                double dot = 0.0;
                for (int j = 0; j < d; j++) dot += centered[i][j] * centered[k][j];
                gram[i][k] = dot;
                gram[k][i] = dot;
            }
        }

        EigenPair pc1 = powerIteration(gram, n, null);
        // Deflate Gram matrix: G' = G - lambda1 * u1 * u1^T
        double[][] deflated = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                deflated[i][j] = gram[i][j] - pc1.eigenvalue * pc1.vector[i] * pc1.vector[j];
            }
        }
        EigenPair pc2 = powerIteration(deflated, n, pc1.vector);

        double s1 = Math.sqrt(Math.max(0.0, pc1.eigenvalue));
        double s2 = Math.sqrt(Math.max(0.0, pc2.eigenvalue));
        double explained = totalVar > 1e-12
                ? Math.min(100.0, ((Math.max(0.0, pc1.eigenvalue) + Math.max(0.0, pc2.eigenvalue)) / totalVar) * 100.0)
                : 100.0;

        List<VectorProjectionResult.ProjectedPoint> points = new ArrayList<>(n);
        points.add(new VectorProjectionResult.ProjectedPoint(
                "QUERY", true, round(pc1.vector[0] * s1), round(pc2.vector[0] * s2), 1.0, Map.of("role", "Query Embedding")
        ));
        for (int i = 0; i < hits.size(); i++) {
            VectorSearchHit hit = hits.get(i);
            points.add(new VectorProjectionResult.ProjectedPoint(
                    hit.id(), false,
                    round(pc1.vector[i + 1] * s1),
                    round(pc2.vector[i + 1] * s2),
                    hit.score(),
                    hit.payload()
            ));
        }

        return new VectorProjectionResult("PCA (Dual Gram 2D)", d, round(explained), points);
    }

    private VectorProjectionResult radialSimilarityProjection(int dim, List<VectorSearchHit> hits) {
        List<VectorProjectionResult.ProjectedPoint> points = new ArrayList<>();
        points.add(new VectorProjectionResult.ProjectedPoint("QUERY", true, 0.0, 0.0, 1.0, Map.of("role", "Query Embedding")));
        int total = Math.max(1, hits.size());
        for (int i = 0; i < hits.size(); i++) {
            VectorSearchHit h = hits.get(i);
            double clampedScore = Math.max(0.0, Math.min(1.0, Math.abs(h.score())));
            double radius = Math.max(0.12, 1.0 - clampedScore * 0.85);
            double angle = (2.0 * Math.PI * i) / total - Math.PI / 2.0;
            points.add(new VectorProjectionResult.ProjectedPoint(
                    h.id(), false,
                    round(radius * Math.cos(angle)),
                    round(radius * Math.sin(angle)),
                    h.score(),
                    h.payload()
            ));
        }
        return new VectorProjectionResult("Similarity Radial Map", dim, 100.0, points);
    }

    private record EigenPair(double eigenvalue, double[] vector) {}

    private EigenPair powerIteration(double[][] mat, int n, double[] orthoTo) {
        double[] v = new double[n];
        for (int i = 0; i < n; i++) v[i] = Math.sin(i + 1.0) + 0.5;
        normalize(v);

        double lambda = 0.0;
        for (int iter = 0; iter < 60; iter++) {
            double[] next = new double[n];
            for (int i = 0; i < n; i++) {
                double sum = 0.0;
                for (int j = 0; j < n; j++) sum += mat[i][j] * v[j];
                next[i] = sum;
            }
            if (orthoTo != null) {
                double proj = dot(next, orthoTo);
                for (int i = 0; i < n; i++) next[i] -= proj * orthoTo[i];
            }
            double norm = Math.sqrt(dot(next, next));
            if (norm < 1e-12) {
                return new EigenPair(0.0, v);
            }
            lambda = dot(next, v);
            for (int i = 0; i < n; i++) v[i] = next[i] / norm;
        }
        return new EigenPair(lambda, v);
    }

    private double dot(double[] a, double[] b) {
        double s = 0.0;
        for (int i = 0; i < a.length; i++) s += a[i] * b[i];
        return s;
    }

    private void normalize(double[] v) {
        double n = Math.sqrt(dot(v, v));
        if (n > 1e-12) {
            for (int i = 0; i < v.length; i++) v[i] /= n;
        }
    }

    private double round(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}
